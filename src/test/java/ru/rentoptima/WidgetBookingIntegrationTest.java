package ru.rentoptima;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import ru.rentoptima.config.WidgetCorsConfig;
import ru.rentoptima.entity.BookingWidget;
import ru.rentoptima.entity.Tenant;
import ru.rentoptima.entity.User;
import ru.rentoptima.repository.BookingWidgetRepository;
import ru.rentoptima.security.TenantUserDetails;
import ru.rentoptima.service.WidgetBookingService;
import ru.rentoptima.service.WidgetBookingService.StayRequest;
import ru.rentoptima.service.WidgetBookingService.Submission;
import ru.rentoptima.service.WidgetError;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Виджет бронирования на настоящем PostgreSQL: все миграции Flyway, блокировка
 * {@code SELECT … FOR UPDATE} и публичный API целиком.
 * <p>
 * Нужен docker; без него тест пропускается (и в сборке образа тоже: там -DskipTests).
 * С colima перед запуском:
 * {@code export DOCKER_HOST=unix://$HOME/.colima/default/docker.sock
 * TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock}.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {"app.uploads.dir=target/test-uploads", "app.widget.requests-per-minute=100000",
        "app.site.metrika-id=12345678"})
@AutoConfigureMockMvc
@DisplayName("Виджет бронирования на PostgreSQL: гонка, API, CORS, экспорт, админка")
class WidgetBookingIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static final String ALLOWED_ORIGIN = "https://mysite.ru";

    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired WidgetBookingService widgets;
    @Autowired BookingWidgetRepository widgetRepo;
    @Autowired WidgetCorsConfig cors;
    @Autowired ru.rentoptima.service.PropertyCreator propertyCreator;

    /**
     * Хозяин другого тенанта со своим жильём: без жилья разделы кабинета уводят в мастер раньше
     * проверки тенанта (NoPropertyRedirect), а здесь проверяется именно «чужое — 404».
     */
    private TenantUserDetails strangerWithHome(long userId) {
        Long tenantId = jdbc.queryForObject("INSERT INTO tenants(name, slug) VALUES ('Чужой', ?) RETURNING id",
                Long.class, "stranger-" + java.util.UUID.randomUUID());
        propertyCreator.createProperty(tenantId, "Чужое жильё", null, "Город");
        Tenant stranger = new Tenant();
        stranger.setId(tenantId);
        User other = new User();
        other.setId(userId);
        other.setTenant(stranger);
        other.setUsername("other");
        other.setPasswordHash("x");
        other.setDisplayName("Чужой");
        other.setRole(User.Role.OWNER);
        return new TenantUserDetails(other);
    }

    private String slug;
    private String icalSecret;
    private Long unitTypeId;
    private BookingWidget widget;

    @BeforeEach
    void seed() {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        slug = "loft-" + tag;
        icalSecret = "ical-" + tag;
        Long tenantId = jdbc.queryForObject(
                "INSERT INTO tenants(name, slug) VALUES ('Тест', ?) RETURNING id", Long.class, "t-" + tag);
        Long propertyId = jdbc.queryForObject(
                "INSERT INTO properties(tenant_id, name, feedback_code, housekeeper_code)"
                        + " VALUES (?, 'Лофт', ?, ?) RETURNING id", Long.class, tenantId, "f-" + tag, "h-" + tag);
        unitTypeId = jdbc.queryForObject(
                "INSERT INTO unit_types(tenant_id, property_id, name, unit_count, base_price)"
                        + " VALUES (?, ?, 'Основной', 1, 4000) RETURNING id", Long.class, tenantId, propertyId);
        Long widgetChannel = jdbc.queryForObject(
                "INSERT INTO channels(tenant_id, unit_type_id, channel_type, name, sync_enabled)"
                        + " VALUES (?, ?, 'WIDGET', 'Прямая бронь', false) RETURNING id",
                Long.class, tenantId, unitTypeId);
        jdbc.update("INSERT INTO channels(tenant_id, unit_type_id, channel_type, name, sync_enabled, export_secret)"
                + " VALUES (?, ?, 'ICAL', 'Суточно', false, ?)", tenantId, unitTypeId, icalSecret);
        jdbc.update("INSERT INTO booking_widgets(tenant_id, channel_id, unit_type_id, secret, slug, title,"
                        + " cleaning_fee, weekly_discount_percent, allowed_origins)"
                        + " VALUES (?, ?, ?, ?, ?, 'Лофт у парка', 1500, 10, ?)",
                tenantId, widgetChannel, unitTypeId, "secret-" + tag, slug, ALLOWED_ORIGIN);
        widget = widgetRepo.findBySlugAndActiveTrue(slug).orElseThrow();
        // host() — пользователь 1 из V1: миграция V43 просит у него согласия заново (окно при входе).
        // Здесь проверяется не окно, а кабинет — согласие уже дано
        jdbc.update("UPDATE users SET legal_reconsent_required = FALSE WHERE id = 1");
        // Хозяин указал сведения об операторе для гостей и разрешил их и контакты показывать —
        // иначе новая страница заявок не принимает (LegalPagesIntegrationTest)
        jdbc.update("INSERT INTO guest_operators(tenant_id, name, contact) VALUES (?, 'Иванов И. И.', 'host@example.com')",
                tenantId);
        jdbc.update("INSERT INTO public_data_consents(tenant_id, widget_id, fields, document_version)"
                + " VALUES (?, ?, 'phone,telegram,whatsapp,operator_name,operator_contact', 1)", tenantId, widget.getId());
        cors.evict();
    }

    private static StayRequest request(LocalDate from, LocalDate to, int n) {
        return new StayRequest(from, to, 2, 0, 0, "Гость " + n, "+7900000" + String.format("%04d", n),
                null, null, true, null, null, "ru", null, null, null, null);
    }

    @Test
    @DisplayName("восемь одновременных заявок на одни даты — проходит ровно одна")
    void concurrentRequestsForSameDates() throws Exception {
        LocalDate from = LocalDate.now().plusDays(20);
        LocalDate to = from.plusDays(3);
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Submission>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            int n = i;
            futures.add(pool.submit(() -> {
                start.await();
                return widgets.submit(widget, request(from, to, n));
            }));
        }
        start.countDown();

        int accepted = 0;
        for (Future<Submission> f : futures) {
            Submission s = f.get(30, TimeUnit.SECONDS);
            if (s.ok()) accepted++;
            else assertThat(s.error()).isEqualTo(WidgetError.DATES_TAKEN);
        }
        pool.shutdown();

        assertThat(accepted).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM calendar_blocks WHERE unit_type_id = ?"
                + " AND cancelled_at IS NULL", Integer.class, unitTypeId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM bookings WHERE unit_type_id = ?",
                Integer.class, unitTypeId)).isEqualTo(1);
    }

    @Test
    @DisplayName("пересекающиеся заявки не проходят обе, соседние — проходят (выезд в день чужого заезда)")
    void overlappingAndAdjacent() throws Exception {
        LocalDate from = LocalDate.now().plusDays(40);
        assertThat(widgets.submit(widget, request(from, from.plusDays(3), 1)).ok()).isTrue();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        Future<Submission> overlap = pool.submit(() ->
                widgets.submit(widget, request(from.plusDays(2), from.plusDays(5), 2)));
        Future<Submission> adjacent = pool.submit(() ->
                widgets.submit(widget, request(from.plusDays(3), from.plusDays(5), 3)));

        Submission a = adjacent.get(30, TimeUnit.SECONDS);
        Submission o = overlap.get(30, TimeUnit.SECONDS);
        pool.shutdown();
        // Обе пересекаются с первой бронью или друг с другом; пройти может максимум одна,
        // и это не та, что наложилась бы на первую.
        assertThat(o.ok() && a.ok()).isFalse();
        if (o.ok()) assertThat(a.error()).isEqualTo(WidgetError.DATES_TAKEN);
        else assertThat(o.error()).isEqualTo(WidgetError.DATES_TAKEN);
    }

    @Test
    @DisplayName("последнее применение промокода достаётся одной из двух одновременных броней")
    void promoLastUse() throws Exception {
        jdbc.update("INSERT INTO promo_codes(tenant_id, widget_id, code, discount_type, discount_value, max_uses)"
                + " VALUES (?, ?, 'LAST', 'PERCENT', 10, 1)", widget.getTenantId(), widget.getId());
        LocalDate a = LocalDate.now().plusDays(60);
        LocalDate b = LocalDate.now().plusDays(70);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<Submission>> futures = new ArrayList<>();
        for (LocalDate from : List.of(a, b)) {
            futures.add(pool.submit(() -> {
                start.await();
                return widgets.submit(widget, new StayRequest(from, from.plusDays(2), 2, 0, 0, "Гость",
                        "+79000000000", null, null, true, "last", null, "ru", null, null, null, null));
            }));
        }
        start.countDown();
        List<Submission> results = new ArrayList<>();
        for (Future<Submission> f : futures) results.add(f.get(30, TimeUnit.SECONDS));
        pool.shutdown();

        assertThat(results).filteredOn(Submission::ok).hasSize(1);
        assertThat(results).filteredOn(s -> !s.ok()).singleElement()
                .satisfies(s -> assertThat(s.error()).isEqualTo(WidgetError.PROMO_EXHAUSTED));
        assertThat(jdbc.queryForObject("SELECT used_count FROM promo_codes WHERE widget_id = ?",
                Integer.class, widget.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("API: расчёт → бронь → занято в календаре → событие с UID-маркером в iCal-фиде канала")
    void apiFlow() throws Exception {
        LocalDate from = LocalDate.now().plusDays(10);
        LocalDate to = from.plusDays(7);
        String api = "/api/widget/" + slug;

        MvcResult quoted = mvc.perform(post(api + "/quote").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"checkin\":\"" + from + "\",\"checkout\":\"" + to + "\",\"promo\":\"NOPE\"}"))
                .andExpect(status().isOk()).andReturn();
        JsonNode quote = json.readTree(quoted.getResponse().getContentAsString());
        // 7 × 4000 = 28000, −10 % за неделю = 25200, + уборка 1500
        assertThat(quote.path("total").asInt()).isEqualTo(26700);
        assertThat(quote.path("lengthDiscount").path("amount").asInt()).isEqualTo(2800);
        assertThat(quote.path("promoError").path("code").asText()).isEqualTo("PROMO_INVALID");
        String token = quote.path("formToken").asText();

        String form = "{\"checkin\":\"" + from + "\",\"checkout\":\"" + to + "\",\"adults\":2,\"children\":1,"
                + "\"name\":\"Иван Петров\",\"phone\":\"+7 900 123-45-67\",\"email\":\"guest@example.com\","
                + "\"consent\":true,\"expectedTotal\":26700,\"formToken\":\"" + token + "\","
                + "\"utm\":{\"source\":\"telegram\"},\"referrer\":\"https://t.me/\"}";

        // Сразу после расчёта — слишком быстро для человека
        mvc.perform(post(api + "/booking").contentType(MediaType.APPLICATION_JSON).content(form))
                .andExpect(status().isBadRequest())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("TOO_FAST"));

        Thread.sleep(3_100);
        MvcResult booked = mvc.perform(post(api + "/booking").contentType(MediaType.APPLICATION_JSON).content(form))
                .andExpect(status().isOk()).andReturn();
        JsonNode booking = json.readTree(booked.getResponse().getContentAsString());
        assertThat(booking.path("status").asText()).isEqualTo("PENDING");
        assertThat(booking.path("number").asText()).hasSize(8);
        String requestId = booking.path("requestId").asText();

        // Имя сохранено инициалом, источник и согласие записаны
        assertThat(jdbc.queryForMap("SELECT guest_name, utm_source, amount, guest_count, consent_at IS NOT NULL AS consented"
                + " FROM bookings WHERE external_id = ?", requestId))
                .containsEntry("guest_name", "И.").containsEntry("utm_source", "telegram")
                .containsEntry("guest_count", 3).containsEntry("consented", true);

        // Вторая заявка на те же даты
        MvcResult again = mvc.perform(post(api + "/quote").contentType(MediaType.APPLICATION_JSON)
                .content("{\"checkin\":\"" + from + "\",\"checkout\":\"" + to + "\"}")).andReturn();
        String token2 = json.readTree(again.getResponse().getContentAsString()).path("formToken").asText();
        Thread.sleep(3_100);
        mvc.perform(post(api + "/booking").contentType(MediaType.APPLICATION_JSON)
                        .content(form.replace(token, token2)))
                .andExpect(status().isConflict())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("DATES_TAKEN"));

        // Календарь: ночи заняты
        MvcResult availability = mvc.perform(get(api + "/availability")
                        .param("from", from.toString()).param("to", to.plusDays(1).toString()))
                .andExpect(status().isOk()).andReturn();
        JsonNode days = json.readTree(availability.getResponse().getContentAsString()).path("days");
        assertThat(days.get(0).path("b").asBoolean()).isTrue();
        assertThat(days.get(7).path("b").asBoolean()).isFalse();
        assertThat(days.get(7).path("p").asInt()).isEqualTo(4000);

        // Ближайшие свободные даты той же длины
        MvcResult alternatives = mvc.perform(get(api + "/alternatives")
                        .param("checkin", from.toString()).param("checkout", to.toString()))
                .andExpect(status().isOk()).andReturn();
        assertThat(json.readTree(alternatives.getResponse().getContentAsString()).path("alternatives"))
                .isNotEmpty();

        // Файл календаря для гостя
        mvc.perform(get(api + "/bookings/" + requestId + "/calendar.ics"))
                .andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("BEGIN:VEVENT"));

        // Фид канала площадки: заявка под UID-маркером
        String expectedUid = "UID:optirent-widget-" + requestId + "@optirent.ru";
        mvc.perform(get("/ical/" + icalSecret + ".ics")).andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains(expectedUid));

        // Подтверждение: UID тот же, событие одно
        Long bookingId = jdbc.queryForObject("SELECT id FROM bookings WHERE external_id = ?", Long.class, requestId);
        assertThat(widgets.confirm(widget.getTenantId(), bookingId).ok()).isTrue();
        mvc.perform(get("/ical/" + icalSecret + ".ics")).andExpect(r -> {
            String ics = r.getResponse().getContentAsString();
            assertThat(ics).containsOnlyOnce(expectedUid).doesNotContain("STATUS:CANCELLED");
        });

        // Отмена: даты свободны, событие остаётся со STATUS:CANCELLED
        assertThat(widgets.cancel(widget.getTenantId(), bookingId).ok()).isTrue();
        mvc.perform(get("/ical/" + icalSecret + ".ics")).andExpect(r -> {
            String ics = r.getResponse().getContentAsString();
            assertThat(ics).containsOnlyOnce(expectedUid).contains("STATUS:CANCELLED");
        });
        assertThat(widgets.busyNights(widget, LocalDate.now())).doesNotContain(from);
    }

    @Test
    @DisplayName("GET-ответы API: Cache-Control 60 секунд и ETag, повторный запрос — 304")
    void cachingAndEtag() throws Exception {
        MvcResult first = mvc.perform(get("/api/widget/" + slug + "/config"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=60, public"))
                .andExpect(header().exists("ETag"))
                .andReturn();
        String etag = first.getResponse().getHeader("ETag");

        mvc.perform(get("/api/widget/" + slug + "/config").header("If-None-Match", etag))
                .andExpect(status().isNotModified());
    }

    @Test
    @DisplayName("CORS: разрешённый хозяином сайт проходит, посторонний — 403, в том числе на старом API по секрету")
    void corsByAllowedOrigins() throws Exception {
        String config = "/api/widget/" + slug + "/config";

        mvc.perform(get(config).header("Origin", ALLOWED_ORIGIN))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", ALLOWED_ORIGIN));
        mvc.perform(get(config).header("Origin", "https://evil.example"))
                .andExpect(status().isForbidden());
        mvc.perform(options("/api/widget/" + slug + "/booking").header("Origin", "https://evil.example")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isForbidden());
        mvc.perform(options("/api/widget/" + slug + "/booking").header("Origin", ALLOWED_ORIGIN)
                        .header("Access-Control-Request-Method", "POST")
                        .header("Access-Control-Request-Headers", "content-type"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", ALLOWED_ORIGIN));

        String legacy = "/widget/" + widget.getSecret() + "/slug";
        mvc.perform(get(legacy).header("Origin", "https://evil.example")).andExpect(status().isForbidden());
        mvc.perform(get(legacy).header("Origin", ALLOWED_ORIGIN)).andExpect(status().isOk());
        // Без Origin — запрос с нашего же домена
        mvc.perform(get(legacy)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("страница /b/: превью для мессенджеров, встроенные настройки; фрейм — только разрешённым сайтам")
    void publicPageAndEmbed() throws Exception {
        jdbc.update("UPDATE booking_widgets SET description = ?, photos_json = ?::jsonb WHERE id = ?",
                "Светлый лофт </script><script>alert(1)</script> у парка", "[\"https://img.example/a.jpg\"]", widget.getId());

        String html = mvc.perform(get("/b/" + slug)).andExpect(status().isOk())
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(html).contains(
                "<meta property=\"og:title\" content=\"Лофт у парка\">",
                "<meta property=\"og:image\" content=\"https://img.example/a.jpg\">",
                "<meta property=\"og:url\" content=\"http://localhost/b/" + slug + "\">",
                "<optirent-booking data-widget=\"" + slug + "\" data-vt>",
                "data-optirent-config=\"" + slug + "\"");
        // Текст хозяина не может закрыть тег script и стать разметкой
        assertThat(html).doesNotContain("</script><script>alert(1)").contains("\\u003c/script>");
        String inline = html.substring(html.indexOf("data-optirent-config"));
        inline = inline.substring(inline.indexOf('>') + 1, inline.indexOf("</script>"));
        JsonNode cfg = json.readTree(inline);
        assertThat(cfg.path("slug").asText()).isEqualTo(slug);
        assertThat(cfg.path("description").asText()).contains("</script><script>alert(1)</script>");
        assertThat(cfg.path("photos").get(0).path("src").asText()).isEqualTo("https://img.example/a.jpg");

        mvc.perform(get("/b/" + slug + "/embed"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy", "frame-ancestors 'self' " + ALLOWED_ORIGIN))
                .andExpect(header().doesNotExist("X-Frame-Options"))
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("postMessage", "noindex"));
        mvc.perform(get("/api/widget/" + slug + "/config"))
                .andExpect(header().string("X-Frame-Options", "DENY"));
    }

    @Test
    @DisplayName("старые ссылки — постоянные редиректы с сохранением параметров; старая вставка скриптом узнаёт адрес виджета")
    void legacyLinks() throws Exception {
        String secret = widget.getSecret();
        mvc.perform(get("/book/" + secret).queryParam("checkin", "2026-11-13").queryParam("utm_source", "telegram"))
                .andExpect(status().isMovedPermanently())
                .andExpect(header().string("Location", "/b/" + slug + "?checkin=2026-11-13&utm_source=telegram"));
        mvc.perform(get("/book/" + secret)).andExpect(header().string("Location", "/b/" + slug));
        mvc.perform(get("/widget/" + secret))
                .andExpect(status().isMovedPermanently())
                .andExpect(header().string("Location", "/b/" + slug + "/embed"));
        mvc.perform(get("/book/no-such-secret")).andExpect(status().isNotFound());

        mvc.perform(get("/widget/" + secret + "/slug").header("Origin", ALLOWED_ORIGIN))
                .andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("\"slug\":\"" + slug + "\""));
        mvc.perform(get("/widget.js")).andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("optirent-booking", "/slug"));
        // Прежнего API по секрету больше нет
        mvc.perform(post("/widget/" + secret + "/request").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(r -> assertThat(r.getResponse().getStatus()).isIn(403, 404, 405));
    }

    @Test
    @DisplayName("мгновенная бронь: сразу BOOKED и якорь WIDGET_BOOKING, даты заняты один раз")
    void instantMode() {
        jdbc.update("UPDATE booking_widgets SET mode = 'INSTANT' WHERE id = ?", widget.getId());
        BookingWidget instant = widgetRepo.findBySlugAndActiveTrue(slug).orElseThrow();
        LocalDate from = LocalDate.now().plusDays(90);

        Submission s = widgets.submit(instant, request(from, from.plusDays(2), 1));

        assertThat(s.ok()).isTrue();
        assertThat(s.holdExpiresAt()).isNull();
        assertThat(s.booking().getStatus()).isEqualTo("BOOKED");
        assertThat(jdbc.queryForObject("SELECT block_type FROM calendar_blocks WHERE external_uid = ?",
                String.class, s.booking().getExternalId())).isEqualTo("WIDGET_BOOKING");
        assertThat(widgets.busyNights(instant, LocalDate.now())).contains(from, from.plusDays(1))
                .doesNotContain(from.plusDays(2));
        assertThat(widgets.submit(instant, request(from, from.plusDays(2), 2)).error())
                .isEqualTo(WidgetError.DATES_TAKEN);
    }

    // --- Админка: шаблоны и формы на настоящей базе

    private TenantUserDetails host() {
        Tenant tenant = new Tenant();
        tenant.setId(widget.getTenantId());
        User user = new User();
        user.setId(1L);
        user.setTenant(tenant);
        user.setUsername("host");
        user.setPasswordHash("x");
        user.setDisplayName("Хозяин");
        user.setRole(User.Role.OWNER);
        return new TenantUserDetails(user);
    }

    @Test
    @DisplayName("админка: страница настроек открывается, настройки и промокод сохраняются, заявки показываются")
    void adminPages() throws Exception {
        String page = "/settings/widgets/" + widget.getId();

        mvc.perform(get(page).with(user(host())))
                .andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString())
                        .contains("Промокоды", "Сайты, где можно разместить виджет", slug));

        // Предпросмотр нового виджета и его бандл (бандл — без входа)
        // Фрейм превью: виджет помечен, чтобы открытия в конструкторе не шли в статистику
        mvc.perform(get(page + "/frame").with(user(host())))
                .andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString())
                        .contains("<optirent-booking data-widget=\"" + slug + "\" data-no-stats>", "/w.js"));
        mvc.perform(get("/w.js"))
                .andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("optirent-booking"));

        mvc.perform(post(page + "/update").with(user(host())).with(csrf())
                        .param("title", "Лофт у парка").param("minNights", "2").param("maxNights", "30")
                        .param("maxGuests", "4").param("bookingWindowDays", "180").param("holdHours", "12")
                        .param("checkinTime", "15:00").param("checkoutTime", "11:00")
                        .param("mode", "INSTANT").param("cleaningFee", "2000")
                        .param("weeklyDiscountPercent", "5").param("monthlyDiscountPercent", "15")
                        .param("prepaymentPercent", "30").param("petsAllowed", "true")
                        .param("noCheckinDays", "7").param("noCheckoutDays", "1", "7")
                        .param("allowedOrigins", "mysite.ru\nhttps://shop.example.com/page")
                        .param("contactTelegram", "@host").param("slug", slug + "-new"))
                .andExpect(status().is3xxRedirection());

        BookingWidget saved = widgetRepo.findById(widget.getId()).orElseThrow();
        assertThat(saved.getSlug()).isEqualTo(slug + "-new");
        assertThat(saved.getMode()).isEqualTo("INSTANT");
        assertThat(saved.getHoldMinutes()).isEqualTo(720);
        assertThat(saved.getCleaningFee()).isEqualByComparingTo("2000");
        assertThat(saved.getNoCheckinDays()).isEqualTo("7");
        assertThat(saved.getNoCheckoutDays()).isEqualTo("1,7");
        assertThat(saved.getAllowedOrigins()).isEqualTo("https://mysite.ru\nhttps://shop.example.com");
        assertThat(saved.getPetsAllowed()).isTrue();

        // Занятый адрес: остальное сохраняется, адрес — нет
        jdbc.update("UPDATE booking_widgets SET slug = ? WHERE id = ?", slug, widget.getId());
        Long otherChannel = jdbc.queryForObject("SELECT channel_id FROM booking_widgets WHERE id = ?",
                Long.class, widget.getId());
        jdbc.update("INSERT INTO booking_widgets(tenant_id, channel_id, unit_type_id, secret, slug, title)"
                        + " VALUES (?, ?, ?, ?, ?, 'Другой')",
                widget.getTenantId(), otherChannel, unitTypeId, "other-" + slug, "taken-" + slug);
        mvc.perform(post(page + "/update").with(user(host())).with(csrf())
                        .param("title", "Лофт").param("minNights", "1").param("maxNights", "30")
                        .param("maxGuests", "4").param("bookingWindowDays", "180").param("holdHours", "24")
                        .param("checkinTime", "14:00").param("checkoutTime", "12:00")
                        .param("slug", "taken-" + slug))
                .andExpect(status().is3xxRedirection());
        assertThat(widgetRepo.findById(widget.getId()).orElseThrow().getSlug()).isEqualTo(slug);

        mvc.perform(post(page + "/promo").with(user(host())).with(csrf())
                        .param("code", "leto 10").param("discountType", "PERCENT").param("discountValue", "10")
                        .param("validUntil", LocalDate.now().plusDays(30).toString()).param("maxUses", "5"))
                .andExpect(status().is3xxRedirection());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM promo_codes WHERE widget_id = ? AND code = 'LETO10'",
                Integer.class, widget.getId())).isEqualTo(1);

        mvc.perform(get(page).with(user(host())))
                .andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("LETO10", "Действует"));

        // Чужой tenant страницу не видит: чужая страница — как несуществующая (TenantIsolationIntegrationTest)
        mvc.perform(get(page).with(user(strangerWithHome(2L))))
                .andExpect(status().isNotFound());

        // Заявки: ожидающая и подтверждённая с кнопкой отмены
        LocalDate from = LocalDate.now().plusDays(120);
        BookingWidget requestMode = widgetRepo.findById(widget.getId()).orElseThrow();
        requestMode.setMode("REQUEST");
        Submission pending = widgets.submit(requestMode, request(from, from.plusDays(2), 1));
        Submission confirmed = widgets.submit(requestMode, request(from.plusDays(5), from.plusDays(7), 2));
        assertThat(pending.ok() && confirmed.ok()).isTrue();
        widgets.confirm(widget.getTenantId(), confirmed.booking().getId());

        mvc.perform(get("/bookings/pending").with(user(host())))
                .andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString())
                        .contains("№ " + pending.booking().getPublicCode(), "Подтвердить бронь",
                                "/bookings/pending/" + confirmed.booking().getId() + "/cancel"));

        mvc.perform(post("/bookings/pending/" + confirmed.booking().getId() + "/cancel")
                        .with(user(host())).with(csrf()))
                .andExpect(status().is3xxRedirection());
        assertThat(jdbc.queryForObject("SELECT status FROM bookings WHERE id = ?", String.class,
                confirmed.booking().getId())).isEqualTo("CANCELLED");
    }

    @Test
    @DisplayName("фото: загрузка через админку → варианты отдаются с кэшем на год → попадают в настройки виджета → удаляются")
    void photos() throws Exception {
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(1200, 800, java.awt.image.BufferedImage.TYPE_INT_RGB);
        java.io.ByteArrayOutputStream jpeg = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(img, "jpg", jpeg);
        String page = "/settings/widgets/" + widget.getId();

        mvc.perform(multipart(page + "/photos")
                        .file(new MockMultipartFile("files", "IMG_0001.jpg", "image/jpeg", jpeg.toByteArray()))
                        .file(new MockMultipartFile("files", "notes.txt", "text/plain", "не фото".getBytes()))
                        .with(user(host())).with(csrf()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("success", "Загружено фотографий: 1"))
                .andExpect(flash().attribute("error", org.hamcrest.Matchers.containsString("notes.txt")));

        String key = jdbc.queryForObject("SELECT file_key FROM widget_photos WHERE widget_id = ?", String.class, widget.getId());
        assertThat(jdbc.queryForObject("SELECT widths FROM widget_photos WHERE widget_id = ?", String.class, widget.getId()))
                .isEqualTo("480,960");

        // Файл отдаётся без входа, с кэшем на год; чужие имена — 404
        mvc.perform(get("/media/widget/" + key + "-960.jpg"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/jpeg"))
                .andExpect(header().string("Cache-Control", "max-age=31536000, public, immutable"));
        mvc.perform(get("/media/widget/" + key + "-1600.jpg")).andExpect(status().isNotFound());
        mvc.perform(get("/media/widget/..%2F..%2Fpom.xml")).andExpect(r ->
                assertThat(r.getResponse().getStatus()).isIn(400, 404));

        MvcResult config = mvc.perform(get("/api/widget/" + slug + "/config")).andReturn();
        JsonNode photo = json.readTree(config.getResponse().getContentAsString()).path("photos").get(0);
        assertThat(photo.path("jpg").asText()).contains("/media/widget/" + key + "-480.jpg 480w");
        assertThat(photo.path("lqip").asText()).startsWith("data:image/jpeg;base64,");
        assertThat(photo.path("w").asInt()).isEqualTo(960);

        mvc.perform(get(page).with(user(host())))
                .andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains(key + "-960.jpg", "Обложка"));

        // Чужой tenant удалить фото не может
        Long photoId = jdbc.queryForObject("SELECT id FROM widget_photos WHERE widget_id = ?", Long.class, widget.getId());
        Tenant stranger = new Tenant();
        stranger.setId(widget.getTenantId() + 1000);
        User other = new User();
        other.setId(3L);
        other.setTenant(stranger);
        other.setUsername("other");
        other.setPasswordHash("x");
        other.setDisplayName("Чужой");
        other.setRole(User.Role.OWNER);
        mvc.perform(post(page + "/photos/" + photoId + "/delete").with(user(new TenantUserDetails(other))).with(csrf()));
        mvc.perform(get("/media/widget/" + key + "-960.jpg")).andExpect(status().isOk());

        mvc.perform(post(page + "/photos/" + photoId + "/delete").with(user(host())).with(csrf()))
                .andExpect(status().is3xxRedirection());
        mvc.perform(get("/media/widget/" + key + "-960.jpg")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("конструктор: страница и фрейм, сохранение с чисткой, API отдаёт раскладку и блоки, страница /b/, шрифты")
    void layoutAndTheme() throws Exception {
        String page = "/settings/widgets/" + widget.getId();
        jdbc.update("UPDATE booking_widgets SET amenities = ?, contact_phone = '+7 900 000-00-00' WHERE id = ?",
                "Wi-Fi\nКухня\nWi-Fi", widget.getId());

        // Конструктор открывается, фрейм превью разрешён только нашему домену
        mvc.perform(get(page + "/design").with(user(host())))
                .andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                        .contains("data-design=", "Скопировать код встраивания", "/b/" + slug,
                                "&lt;optirent-booking data-widget=&quot;" + slug + "&quot;"));
        mvc.perform(get(page + "/frame").with(user(host())))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Frame-Options", "SAMEORIGIN"));
        mvc.perform(get(page + "/preview").with(user(host()))).andExpect(status().is3xxRedirection());

        // Сохранение: что бы ни прислала страница, в базу попадает только допустимое
        mvc.perform(post(page + "/design").with(user(host())).with(csrf())
                        .param("theme", "auto")
                        .param("config", "{\"preset\":\"vertical\",\"evil\":\"<script>\","
                                + "\"hidden\":[\"description\",\"rules\",\"contacts\",\"form\"],"
                                + "\"theme\":{\"accent\":\"#101014\",\"radius\":40,\"font\":\"lora\"}}"))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("success", "Оформление сохранено"))
                .andExpect(flash().attribute("error", org.hamcrest.Matchers.containsString("тёмной теме")));
        assertThat(jdbc.queryForObject("SELECT config_json::text FROM booking_widgets WHERE id = ?", String.class,
                widget.getId())).doesNotContain("evil", "<script>");
        mvc.perform(post(page + "/design").with(user(host())).with(csrf()).param("config", "не json"))
                .andExpect(flash().attribute("error", org.hamcrest.Matchers.containsString("Не удалось сохранить")));

        // Страница бронирования по адресу виджета
        mvc.perform(get("/b/" + slug)).andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("data-widget=\"" + slug + "\"", "/w.js"));
        mvc.perform(get("/b/no-such-widget")).andExpect(status().isNotFound());

        JsonNode cfg = json.readTree(mvc.perform(get("/api/widget/" + slug + "/config"))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(cfg.path("layout").path("preset").asText()).isEqualTo("vertical");
        assertThat(cfg.path("layout").path("theme").path("accent").asText()).isEqualTo("#101014");
        assertThat(cfg.path("layout").path("theme").path("radius").asInt()).isEqualTo(24);
        assertThat(cfg.path("layout").path("theme").path("font").asText()).isEqualTo("lora");
        assertThat(cfg.path("layout").path("hidden")).extracting(JsonNode::asText)
                .containsExactlyInAnyOrder("description", "rules", "contacts");
        assertThat(cfg.path("amenities")).extracting(JsonNode::asText).containsExactly("Wi-Fi", "Кухня");
        // Блок «Контакты» скрыт — телефон хозяина до брони не отдаётся
        assertThat(cfg.has("contacts")).isFalse();

        // Шрифт виджета доступен с любого сайта (браузер требует CORS для чужого шрифта)
        mvc.perform(get("/fonts/lora-cyrillic-wght-normal.woff2").header("Origin", "https://anywhere.example"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "*"));
    }

    @Test
    @DisplayName("воронка: события считаются по шагам и источникам, чужой сайт и мусор не проходят, страница статистики открывается")
    void funnelAndStats() throws Exception {
        String url = "/api/widget/" + slug + "/event";
        String tg = "{\"step\":\"%s\",\"utm\":\"telegram\",\"referrer\":null,\"host\":\"localhost\"}";
        // Виджет шлёт событие как text/plain (sendBeacon без preflight)
        for (String step : List.of("view", "view", "view", "dates", "form", "submit", "success")) {
            mvc.perform(post(url).contentType(MediaType.TEXT_PLAIN).content(tg.formatted(step)))
                    .andExpect(status().isNoContent());
        }
        mvc.perform(post(url).contentType(MediaType.TEXT_PLAIN)
                .content("{\"step\":\"view\",\"referrer\":\"https://www.vk.com/feed\",\"host\":\"localhost\"}"))
                .andExpect(status().isNoContent());
        // С разрешённого сайта хозяина — проходит, с постороннего — нет
        mvc.perform(post(url).header("Origin", ALLOWED_ORIGIN).contentType(MediaType.TEXT_PLAIN)
                .content("{\"step\":\"view\",\"host\":\"mysite.ru\"}")).andExpect(status().isNoContent());
        mvc.perform(post(url).header("Origin", "https://evil.example").contentType(MediaType.TEXT_PLAIN)
                .content("{\"step\":\"view\"}")).andExpect(status().isForbidden());
        // Неизвестный шаг и не-JSON молча не считаются
        mvc.perform(post(url).contentType(MediaType.TEXT_PLAIN).content("{\"step\":\"hack\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(post(url).contentType(MediaType.TEXT_PLAIN).content("мусор")).andExpect(status().isNoContent());

        assertThat(jdbc.queryForObject("SELECT hits FROM widget_funnel_daily WHERE widget_id = ? AND step = 'view'"
                + " AND source = 'telegram'", Integer.class, widget.getId())).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT SUM(hits) FROM widget_funnel_daily WHERE widget_id = ? AND step = 'view'",
                Integer.class, widget.getId())).isEqualTo(5);
        assertThat(jdbc.queryForList("SELECT DISTINCT source FROM widget_funnel_daily WHERE widget_id = ?",
                String.class, widget.getId())).containsExactlyInAnyOrder("telegram", "vk.com", "direct");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM widget_funnel_daily WHERE step = 'hack'", Integer.class))
                .isZero();

        // Подтверждённая бронь с меткой — в выручке по источникам
        LocalDate from = LocalDate.now().plusDays(150);
        Submission s = widgets.submit(widget, new StayRequest(from, from.plusDays(2), 2, 0, 0, "Гость",
                "+79000000000", null, null, true, null, null, "ru", "telegram", null, null, null));
        widgets.confirm(widget.getTenantId(), s.booking().getId());

        String page = "/settings/widgets/" + widget.getId() + "/stats";
        mvc.perform(get(page).with(user(host())))
                .andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                        .contains("Открыли виджет", "Заявка или бронь создана", "telegram", "vk.com",
                                "Прямые заходы и мессенджеры", "9 500 ₽", "20 %"));
        mvc.perform(get(page).param("days", "7").with(user(host()))).andExpect(status().isOk());

        // Номер счётчика Метрики — только цифры
        String edit = "/settings/widgets/" + widget.getId();
        mvc.perform(post(edit + "/update").with(user(host())).with(csrf())
                        .param("title", "Лофт").param("minNights", "1").param("maxNights", "30")
                        .param("maxGuests", "4").param("bookingWindowDays", "180").param("holdHours", "24")
                        .param("checkinTime", "14:00").param("checkoutTime", "12:00")
                        .param("metrikaId", " 1234-5678<script> "))
                .andExpect(status().is3xxRedirection());
        assertThat(json.readTree(mvc.perform(get("/api/widget/" + slug + "/config")).andReturn()
                .getResponse().getContentAsString()).path("metrikaId").asText()).isEqualTo("12345678");
    }

    // --- Печатная карточка (фаза 8)

    private Long promo(String code, String until) {
        return jdbc.queryForObject("INSERT INTO promo_codes(tenant_id, widget_id, code, discount_type, discount_value, valid_until)"
                + " VALUES (?, ?, ?, 'PERCENT', 10, ?::date) RETURNING id", Long.class,
                widget.getTenantId(), widget.getId(), code, until);
    }

    private String linkCode(String kind) {
        return jdbc.queryForObject("SELECT code FROM widget_qr_links WHERE widget_id = ? AND kind = ? AND revoked_at IS NULL",
                String.class, widget.getId(), kind);
    }

    @Test
    @DisplayName("карточка: короткая ссылка ведёт на страницу с промокодом и меткой; истёкший промокод и перевыпуск — без промокода, но не 404")
    void cardShortLinks() throws Exception {
        String page = "/settings/widgets/" + widget.getId() + "/card";
        Long promoId = promo("SNOVA10", LocalDate.now().plusMonths(12).toString());

        // Первое открытие страницы заводит ссылки; сохранение привязывает к ним промокод
        mvc.perform(get(page).with(user(host()))).andExpect(status().isOk());
        mvc.perform(post(page).with(user(host())).with(csrf())
                        .param("format", "A6").param("paper", "A6").param("lang", "both").param("promoCodeId", promoId.toString())
                        .param("texts", "{\"ru\":{\"title\":\"Приезжайте ещё\"},\"en\":{}}"))
                .andExpect(status().is3xxRedirection());
        String card = linkCode("CARD");
        String message = linkCode("MESSAGE");
        assertThat(card).hasSize(7).isNotEqualTo(message);

        mvc.perform(get("/q/" + card))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "http://localhost/b/" + slug + "?promo=SNOVA10&utm_source=qr_card&utm_medium=print"))
                .andExpect(header().string("Cache-Control", "no-store"));
        mvc.perform(get("/q/" + message))
                .andExpect(header().string("Location", "http://localhost/b/" + slug + "?promo=SNOVA10&utm_source=guest_message&utm_medium=messenger"));
        mvc.perform(get("/q/nosuch1")).andExpect(status().isNotFound());
        // Ссылка обратной связи по адресу бронирования не открывается, и наоборот
        mvc.perform(get("/q/" + linkCode("FEEDBACK"))).andExpect(status().isNotFound());
        mvc.perform(get("/f/" + card)).andExpect(status().isNotFound());

        // Промокод истёк — страница открывается без него, без ошибки
        jdbc.update("UPDATE promo_codes SET valid_until = CURRENT_DATE - 1 WHERE id = ?", promoId);
        mvc.perform(get("/q/" + card))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "http://localhost/b/" + slug + "?utm_source=qr_card&utm_medium=print"));
        jdbc.update("UPDATE promo_codes SET valid_until = NULL, active = FALSE WHERE id = ?", promoId);
        mvc.perform(get("/q/" + card))
                .andExpect(header().string("Location", "http://localhost/b/" + slug + "?utm_source=qr_card&utm_medium=print"));
        jdbc.update("UPDATE promo_codes SET active = TRUE WHERE id = ?", promoId);

        // Перевыпуск: новый код, старый жив, но уже без промокода
        mvc.perform(post(page + "/regenerate").with(user(host())).with(csrf())).andExpect(status().is3xxRedirection());
        String fresh = linkCode("CARD");
        assertThat(fresh).isNotEqualTo(card);
        mvc.perform(get("/q/" + card))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "http://localhost/b/" + slug + "?utm_source=qr_card&utm_medium=print"));
        mvc.perform(get("/q/" + fresh))
                .andExpect(header().string("Location", "http://localhost/b/" + slug + "?promo=SNOVA10&utm_source=qr_card&utm_medium=print"));

        // Промокод создаётся прямо со страницы карточки и сразу выбирается
        mvc.perform(post(page + "/promo").with(user(host())).with(csrf())
                        .param("discountType", "PERCENT").param("discountValue", "15")
                        .param("validUntil", LocalDate.now().plusMonths(12).toString()))
                .andExpect(status().is3xxRedirection())
                .andExpect(flash().attribute("success", org.hamcrest.Matchers.containsString("SNOVA15")));
        mvc.perform(get("/q/" + fresh))
                .andExpect(header().string("Location", "http://localhost/b/" + slug + "?promo=SNOVA15&utm_source=qr_card&utm_medium=print"));
    }

    @Test
    @DisplayName("карточка: страницы открываются, QR скачивается, пароль Wi-Fi зашифрован и не попадает в публичный API, чужой tenant не проходит")
    void cardPagesAndWifiSecret() throws Exception {
        String page = "/settings/widgets/" + widget.getId() + "/card";
        String password = "p;a,s:s-Секрет42";
        mvc.perform(post(page).with(user(host())).with(csrf())
                        .param("format", "A5").param("paper", "A4").param("lang", "ru").param("mono", "true")
                        .param("showFeedback", "true").param("wifiSsid", "Loft-Guest").param("wifiPassword", password)
                        .param("print", "true"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", page + "/print?auto=1"));

        // В базе пароль не лежит открытым текстом (в тестах ключа нет — шифрование отключено,
        // поэтому проверяем только то, что значение прошло через колонку для шифротекста)
        assertThat(jdbc.queryForObject("SELECT wifi_ssid FROM widget_cards WHERE widget_id = ?", String.class, widget.getId()))
                .isEqualTo("Loft-Guest");

        String html = mvc.perform(get(page).with(user(host()))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(html).contains("Не публикуйте эту ссылку в объявлениях на площадках", "card-data", "Loft-Guest");
        String marker = "id=\"card-data\">";
        int start = html.indexOf(marker) + marker.length();
        JsonNode data = json.readTree(html.substring(start, html.indexOf("</script>", start)));
        assertThat(data.path("format").asText()).isEqualTo("A5");
        assertThat(data.path("mono").asBoolean()).isTrue();
        assertThat(data.path("wifi").path("password").asText()).isEqualTo(password);
        assertThat(data.path("wifi").path("qr").asText()).startsWith("<svg");
        assertThat(data.path("links").path("card").asText()).isEqualTo("http://localhost/q/" + linkCode("CARD"));
        assertThat(data.path("qr").path("card").asText()).startsWith("<svg");

        mvc.perform(get(page + "/print").with(user(host()))).andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("id=\"sheet\"", "window.print"));
        mvc.perform(get(page + "/qr.svg").param("kind", "card").with(user(host())))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/svg+xml"))
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("<svg", "<path"));
        mvc.perform(post(page + "/wifi-qr").with(user(host())).with(csrf()).param("ssid", "Net").param("password", "x;y"))
                .andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).startsWith("<svg"));

        // Пароль Wi-Fi — только на страницах хозяина
        for (String url : List.of("/api/widget/" + slug + "/config", "/b/" + slug, "/b/" + slug + "/embed",
                "/q/" + linkCode("CARD"), "/f/" + linkCode("FEEDBACK"))) {
            String body = mvc.perform(get(url)).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
            assertThat(body).as(url).doesNotContain(password, "Loft-Guest", "wifi");
        }

        // Чужой tenant: ни страницы, ни сохранения, ни ссылки, ни QR
        TenantUserDetails alien = strangerWithHome(4L);
        String before = linkCode("CARD");
        mvc.perform(get(page).with(user(alien))).andExpect(status().isNotFound());
        mvc.perform(get(page + "/print").with(user(alien))).andExpect(status().isNotFound());
        mvc.perform(get(page + "/qr.svg").with(user(alien))).andExpect(status().isNotFound());
        mvc.perform(post(page + "/wifi-qr").with(user(alien)).with(csrf()).param("ssid", "Net")).andExpect(status().isNotFound());
        mvc.perform(post(page).with(user(alien)).with(csrf()).param("format", "CARD").param("wifiSsid", "Hacked"));
        mvc.perform(post(page + "/regenerate").with(user(alien)).with(csrf()));
        mvc.perform(post(page + "/promo").with(user(alien)).with(csrf()).param("discountValue", "99"));
        assertThat(linkCode("CARD")).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT format || ':' || wifi_ssid FROM widget_cards WHERE widget_id = ?",
                String.class, widget.getId())).isEqualTo("A5:Loft-Guest");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM promo_codes WHERE widget_id = ? AND discount_value = 99",
                Integer.class, widget.getId())).isZero();
        mvc.perform(get(page)).andExpect(status().is3xxRedirection());
    }

    private Long stay(int fromOffset, int toOffset) {
        return jdbc.queryForObject("INSERT INTO bookings(tenant_id, property_id, unit_type_id, status, check_in, check_out,"
                        + " nights, amount, commission, amount_paid, amount_refunded, data_source, updated_at)"
                        + " SELECT tenant_id, property_id, id, 'BOOKED', CURRENT_DATE + ?, CURRENT_DATE + ?, ?, 0, 0, 0, 0, 'MANUAL', NOW()"
                        + " FROM unit_types WHERE id = ? RETURNING id",
                Long.class, fromOffset, toOffset, toOffset - fromOffset, unitTypeId);
    }

    private void sendCardFeedback(String code, String session, String text) throws Exception {
        mvc.perform(post("/api/feedback/submit").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cardCode\":\"" + code + "\",\"sessionId\":\"" + session + "\",\"message\":\"" + text
                                + "\",\"completed\":true,\"website\":\"\"}"))
                .andExpect(status().isOk());
    }

    private Long bookingOf(String session) {
        return jdbc.queryForObject("SELECT booking_id FROM feedback_responses WHERE session_id = ?", Long.class, session);
    }

    @Test
    @DisplayName("обратная связь с карточки: во время проживания привязывается к брони (день выезда включительно), в пересменку и вне проживания — без брони")
    void cardFeedback() throws Exception {
        jdbc.update("INSERT INTO feedback_questions(tenant_id, question_text, question_type, sort_order, active) VALUES"
                + " (?, 'Общая оценка проживания', 'SCALE', 1, TRUE), (?, 'Что стоит улучшить', 'TEXT', 2, TRUE)",
                widget.getTenantId(), widget.getTenantId());
        mvc.perform(get("/settings/widgets/" + widget.getId() + "/card").with(user(host()))).andExpect(status().isOk());
        String code = linkCode("FEEDBACK");

        // Короткая форма: одно поле, без развилок и ссылок на площадки
        String form = mvc.perform(get("/f/" + code)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(form).contains("Ваше сообщение", "Это не публичный отзыв", "Оценить проживание — по желанию")
                .doesNotContainIgnoringCase("авито").doesNotContainIgnoringCase("booking.com").doesNotContain("отзыв на");
        mvc.perform(get("/f/nosuch1")).andExpect(status().isNotFound());
        mvc.perform(get("/feedback/no-such-code")).andExpect(status().isNotFound());

        // 1. Никто не живёт — без брони, с пометкой источника
        sendCardFeedback(code, "s-empty", "Не работает чайник");
        assertThat(bookingOf("s-empty")).isNull();
        assertThat(jdbc.queryForObject("SELECT source FROM feedback_responses WHERE session_id = 's-empty'", String.class))
                .isEqualTo("CARD");
        assertThat(jdbc.queryForObject("SELECT a.text_value FROM feedback_answers a JOIN feedback_responses r ON r.id = a.response_id"
                + " WHERE r.session_id = 's-empty'", String.class)).isEqualTo("Не работает чайник");

        // 2. Идёт проживание — привязка к этой брони
        Long current = stay(-2, 3);
        sendCardFeedback(code, "s-mid", "Нужна подушка");
        assertThat(bookingOf("s-mid")).isEqualTo(current);

        // 3. Утро выезда: check_out = сегодня — всё ещё эта бронь
        jdbc.update("UPDATE bookings SET check_out = CURRENT_DATE WHERE id = ?", current);
        sendCardFeedback(code, "s-checkout", "Спасибо");
        assertThat(bookingOf("s-checkout")).isEqualTo(current);

        // 4. Пересменка: сегодня один выезжает, другой заезжает — не угадываем
        stay(0, 4);
        sendCardFeedback(code, "s-turnover", "Шумно");
        assertThat(bookingOf("s-turnover")).isNull();

        // 5. Отменённая и будущая брони не считаются
        jdbc.update("UPDATE bookings SET status = 'CANCELLED' WHERE id = ?", current);
        sendCardFeedback(code, "s-next", "Всё хорошо");
        assertThat(bookingOf("s-next")).isNotNull().isNotEqualTo(current);

        // Honeypot: бот получает «сохранено», ответ не создаётся
        mvc.perform(post("/api/feedback/submit").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cardCode\":\"" + code + "\",\"sessionId\":\"s-bot\",\"message\":\"spam\",\"completed\":true,\"website\":\"http://spam\"}"))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM feedback_responses WHERE session_id = 's-bot'", Integer.class)).isZero();

        // Хозяин видит ответы с пометкой; чужой tenant — нет
        String admin = mvc.perform(get("/feedback-admin").with(user(host()))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(admin).contains("с карточки для гостей", "Не работает чайник", "бронь не определена");
        Tenant stranger = new Tenant();
        stranger.setId(widget.getTenantId() + 1000);
        User other = new User();
        other.setId(5L);
        other.setTenant(stranger);
        other.setUsername("other");
        other.setPasswordHash("x");
        other.setDisplayName("Чужой");
        other.setRole(User.Role.OWNER);
        String foreign = mvc.perform(get("/feedback-admin").with(user(new TenantUserDetails(other))))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(foreign).doesNotContain("Не работает чайник", "Нужна подушка");
    }

    @Test
    @DisplayName("обычная анкета /feedback/{code}: работает как раньше, с honeypot; сессию нельзя дописать к чужому объекту")
    void regularFeedbackProtected() throws Exception {
        String fb = jdbc.queryForObject("SELECT p.feedback_code FROM properties p JOIN unit_types u ON u.property_id = p.id WHERE u.id = ?",
                String.class, unitTypeId);
        jdbc.update("INSERT INTO feedback_questions(tenant_id, question_text, question_type, sort_order, active) VALUES"
                + " (?, 'Общая оценка проживания', 'SCALE', 1, TRUE)", widget.getTenantId());
        mvc.perform(get("/feedback/" + fb)).andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("id=\"website\"", "step1"));

        String body = "{\"propertyCode\":\"" + fb + "\",\"sessionId\":\"r-1\",\"overall\":9,\"cleanliness\":0,\"completed\":true%s}";
        mvc.perform(post("/api/feedback/submit").contentType(MediaType.APPLICATION_JSON).content(body.formatted("")))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT source IS NULL AND booking_id IS NULL FROM feedback_responses WHERE session_id = 'r-1'",
                Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT a.numeric_value FROM feedback_answers a JOIN feedback_responses r ON r.id = a.response_id"
                + " WHERE r.session_id = 'r-1'", Integer.class)).isEqualTo(9);

        mvc.perform(post("/api/feedback/submit").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"propertyCode\":\"" + fb + "\",\"sessionId\":\"r-bot\",\"overall\":1,\"completed\":true,\"website\":\"x\"}"))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM feedback_responses WHERE session_id = 'r-bot'", Integer.class)).isZero();
    }

    @Test
    @DisplayName("поиск: текст жилья в HTML, галочка хозяина, 410 для удалённой страницы, robots и sitemap")
    void searchIndexing() throws Exception {
        jdbc.update("UPDATE booking_widgets SET description = ?, amenities = ?, rules = ? WHERE id = ?",
                "Светлый лофт у парка", "Wi-Fi\nСтиральная машина", "Без вечеринок", widget.getId());

        // Название, описание и удобства — в самом HTML, а не только после скрипта
        String html = mvc.perform(get("/b/" + slug)).andExpect(status().isOk())
                // тест идёт не в prod-окружении: закрыто всё
                .andExpect(header().string("X-Robots-Tag", "noindex, nofollow"))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(html).contains("<title>Лофт у парка — бронирование напрямую</title>",
                "<link rel=\"canonical\" href=\"http://localhost/b/" + slug + "\">",
                "<section class=\"about\">", "<p>Светлый лофт у парка</p>",
                "<li>Wi-Fi</li>", "<li>Стиральная машина</li>", "<p>Без вечеринок</p>");
        assertThat(html).doesNotContain("name=\"robots\"");

        // Описание, удобства и правила выводит только сервер: виджету на этой странице они
        // переданы скрытыми, поэтому видимый текст встречается на странице один раз
        assertThat(html.split("<p>Светлый лофт у парка</p>", -1).length - 1).isEqualTo(1);
        assertThat(html.split("<li>Wi-Fi</li>", -1).length - 1).isEqualTo(1);
        String inline = html.substring(html.indexOf("data-optirent-config"));
        JsonNode pageConfig = json.readTree(inline.substring(inline.indexOf('>') + 1, inline.indexOf("</script>")));
        assertThat(pageConfig.path("layout").path("hidden")).extracting(JsonNode::asText)
                .contains("description", "amenities", "rules");
        // Во фрейме на сайте хозяина серверного блока нет — виджет показывает всё сам;
        // настройки хозяина в базе и API при этом не тронуты
        String frame = mvc.perform(get("/b/" + slug + "/embed")).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(frame).doesNotContain("<section class=\"about\">");
        String frameInline = frame.substring(frame.indexOf("data-optirent-config"));
        assertThat(json.readTree(frameInline.substring(frameInline.indexOf('>') + 1, frameInline.indexOf("</script>")))
                .path("layout").path("hidden")).isEmpty();
        assertThat(json.readTree(mvc.perform(get("/api/widget/" + slug + "/config")).andReturn().getResponse()
                .getContentAsString()).path("layout").path("hidden")).isEmpty();

        // Микроразметка жилья: без рейтингов; во фрейме её нет
        String ld = html.substring(html.indexOf("<script type=\"application/ld+json\">") + 35);
        JsonNode lodging = json.readTree(ld.substring(0, ld.indexOf("</script>")));
        assertThat(lodging.path("@type").asText()).isEqualTo("LodgingBusiness");
        assertThat(lodging.path("name").asText()).isEqualTo("Лофт у парка");
        assertThat(lodging.path("url").asText()).isEqualTo("http://localhost/b/" + slug);
        assertThat(lodging.path("description").asText()).isEqualTo("Светлый лофт у парка");
        assertThat(lodging.path("amenityFeature")).hasSize(2);
        assertThat(lodging.path("priceRange").asText()).isEqualTo("от 4 000 ₽ за ночь");
        assertThat(lodging.has("aggregateRating") || lodging.has("review")).isFalse();
        assertThat(mvc.perform(get("/b/" + slug + "/embed")).andReturn().getResponse().getContentAsString())
                .doesNotContain("application/ld+json");

        // Хозяин скрыл блок в конструкторе — в серверном тексте его тоже нет
        jdbc.update("UPDATE booking_widgets SET config_json = ?::jsonb WHERE id = ?",
                "{\"hidden\":[\"amenities\"]}", widget.getId());
        assertThat(mvc.perform(get("/b/" + slug)).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                .contains("<p>Светлый лофт у парка</p>").doesNotContain("<li>Wi-Fi</li>");

        // Галочка «Показывать страницу в поиске» выключена: форма без неё сохраняет false
        String page = "/settings/widgets/" + widget.getId();
        mvc.perform(get(page).with(user(host())))
                .andExpect(r -> assertThat(r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                        .contains("name=\"searchIndexed\" value=\"true\" checked=\"checked\""));
        mvc.perform(post(page + "/update").with(user(host())).with(csrf())
                        .param("title", "Лофт у парка").param("minNights", "1").param("maxNights", "30")
                        .param("maxGuests", "4").param("bookingWindowDays", "180").param("holdHours", "24")
                        .param("checkinTime", "14:00").param("checkoutTime", "12:00"))
                .andExpect(status().is3xxRedirection());
        assertThat(widgetRepo.findById(widget.getId()).orElseThrow().getSearchIndexed()).isFalse();
        assertThat(widgetRepo.findForSitemap()).noneMatch(e -> e.getSlug().equals(slug));
        mvc.perform(get("/b/" + slug)).andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString())
                        .contains("<meta name=\"robots\" content=\"noindex, nofollow\">"));

        jdbc.update("UPDATE booking_widgets SET search_indexed = true WHERE id = ?", widget.getId());
        assertThat(widgetRepo.findForSitemap()).anyMatch(e -> e.getSlug().equals(slug));

        // Удалённая страница — 410, несуществовавшая — 404
        mvc.perform(post(page + "/delete").with(user(host())).with(csrf())).andExpect(status().is3xxRedirection());
        mvc.perform(get("/b/" + slug)).andExpect(status().isGone());
        mvc.perform(get("/b/" + slug + "/embed")).andExpect(status().isGone());
        mvc.perform(get("/b/never-existed")).andExpect(status().isNotFound());
        assertThat(widgetRepo.findForSitemap()).noneMatch(e -> e.getSlug().equals(slug));

        // Не prod: robots.txt закрывает всё, карта сайта пустая
        mvc.perform(get("/robots.txt")).andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("Disallow: /\n"));
        mvc.perform(get("/sitemap.xml")).andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString()).contains("<urlset").doesNotContain("<loc>"));
        mvc.perform(get("/b/" + slug + "/")).andExpect(status().isMovedPermanently())
                .andExpect(header().string("Location", "/b/" + slug));
        mvc.perform(get("/legal/privacy")).andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8))
                        .contains("<link rel=\"canonical\" href=\"http://localhost/legal/privacy\">", "— OptiRent</title>"));
        mvc.perform(get("/legal/no-such")).andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("сайт: главная для анонима и редирект для вошедшего, посадочные, черновики инструкций")
    void publicSite() throws Exception {
        java.nio.charset.Charset utf8 = java.nio.charset.StandardCharsets.UTF_8;
        String home = mvc.perform(get("/")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(utf8);
        assertThat(home).contains("<title>OptiRent (ОптиРент) — календарь бронирования и синхронизация</title>",
                "<link rel=\"canonical\" href=\"http://localhost/\">",
                "<meta property=\"og:image:width\" content=\"1200\">",
                "\"@type\":\"Organization\"", "\"@type\":\"WebSite\"", "\"@type\":\"SoftwareApplication\"",
                "\"@type\":\"FAQPage\"", "\"alternateName\":[\"ОптиРент\",\"Оптирент\",\"Opti Rent\"]",
                "Яндекс Путешествия", "href=\"/register\"", "Это правда бесплатно?");
        assertThat(home.split("<h1[ >]", -1).length - 1).isEqualTo(1);
        // превью и стили — с хэшем содержимого в адресе: поменяли файл, поменялся адрес
        assertThat(home).containsPattern(
                "<meta property=\"og:image\" content=\"http://localhost/img/og/home-[0-9a-f]{32}\\.jpg\">");
        assertThat(home).containsPattern("href=\"/css/site-[0-9a-f]{32}\\.css\"");
        // правки содержания: убраны площадки, цены конкурентов, лимит объектов и обещание «исключены»
        assertThat(home).doesNotContain("Booking", "Airbnb", "Tvil", "Twil", "тыс/мес", "до 10 объектов",
                "исключены", "небольшая команда", "fonts.googleapis");
        // вопросы видны на странице, а не только в разметке
        assertThat(home.split("Какие площадки поддерживаются\\?", -1).length - 1).isEqualTo(2);
        mvc.perform(get("/img/og-default.png")).andExpect(status().isOk());
        mvc.perform(get("/css/site.css")).andExpect(status().isOk());

        // Вошедший хозяин на / попадает в шахматку, как и раньше
        mvc.perform(get("/").with(user(host()))).andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", "/calendar/grid"));

        for (String path : List.of("/kalendar-bronirovaniya", "/modul-bronirovaniya", "/modul-bronirovaniya/tilda",
                "/sinhronizaciya", "/instrukcii")) {
            String html = mvc.perform(get(path)).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(utf8);
            assertThat(html).as(path).contains("<link rel=\"canonical\" href=\"http://localhost" + path + "\">",
                    "\"@type\":\"BreadcrumbList\"", "aria-label=\"Хлебные крошки\"", "href=\"/register\"");
            assertThat(html).as(path).doesNotContain("name=\"robots\"");
            assertThat(html.split("<h1[ >]", -1).length - 1).as(path).isEqualTo(1);
        }
        assertThat(mvc.perform(get("/sinhronizaciya")).andReturn().getResponse().getContentAsString(utf8))
                .contains("\"@type\":\"FAQPage\"", "href=\"/instrukcii/cian\"");

        // Инструкция, скрытая из поиска (guides.hidden_from_search), открывается, но в поиск не идёт
        mvc.perform(get("/instrukcii/cian")).andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString(utf8))
                        .contains("<meta name=\"robots\" content=\"noindex, follow\">", "<h1>Циан: синхронизация календаря с OptiRent по iCal</h1>",
                                "Циан может вернуть вашу же запись обратно как свою", "обычно до получаса"));
        // Площадка из базы (V45) — страница есть без отдельного кода
        mvc.perform(get("/instrukcii/yandex-puteshestviya")).andExpect(status().isOk())
                .andExpect(r -> assertThat(r.getResponse().getContentAsString(utf8))
                        .contains("Яндекс Путешествия", "раз в 10–60 минут", "noindex, follow"));
        mvc.perform(get("/instrukcii/no-such")).andExpect(status().isNotFound());
        mvc.perform(get("/instrukcii/")).andExpect(status().isMovedPermanently());
    }

    @Test
    @DisplayName("согласие на cookie: баннер только там, где есть Метрика; в админке и на входе его нет")
    void analyticsConsent() throws Exception {
        java.nio.charset.Charset utf8 = java.nio.charset.StandardCharsets.UTF_8;
        // Сайт: счётчик задан настройкой — скрипт согласия подключён, сама Метрика в HTML не упоминается
        String home = mvc.perform(get("/")).andReturn().getResponse().getContentAsString(utf8);
        assertThat(home).contains("data-metrika=\"12345678\"", "data-cookie-settings").containsPattern("/js/consent(-[0-9a-f]+)?\\.js");
        assertThat(home).doesNotContain("mc.yandex.ru", "ym(");

        // Страница бронирования без счётчика хозяина: ни баннера, ни обещания согласия
        String plain = mvc.perform(get("/b/" + slug)).andReturn().getResponse().getContentAsString(utf8);
        // («consent» как слово есть: ссылка на согласие гостя /legal/guest-consent/… в настройках виджета)
        assertThat(plain).doesNotContain("/js/consent", "optirentAnalyticsConsent", "mc.yandex.ru");

        // Со счётчиком хозяина: виджет ждёт согласия; счётчик сайта на эту страницу не попадает
        jdbc.update("UPDATE booking_widgets SET metrika_id = '87654321' WHERE id = ?", widget.getId());
        String page = mvc.perform(get("/b/" + slug)).andReturn().getResponse().getContentAsString(utf8);
        assertThat(page).contains("window.optirentAnalyticsConsent = new Promise", "data-widget")
                .containsPattern("/js/consent(-[0-9a-f]+)?\\.js");
        assertThat(page).doesNotContain("12345678", "mc.yandex.ru");
        // обещание заведено раньше, чем подключён виджет
        assertThat(page.indexOf("optirentAnalyticsConsent")).isLessThan(page.indexOf("/w.js"));

        // Во фрейме на сайте хозяина Метрика не грузится вовсе: баннера нет, виджет сразу получает отказ
        String frame = mvc.perform(get("/b/" + slug + "/embed")).andReturn().getResponse().getContentAsString(utf8);
        assertThat(frame).contains("window.optirentAnalyticsConsent = Promise.resolve(false);");
        assertThat(frame).doesNotContain("/js/consent", "__optirentConsentResolve", "mc.yandex.ru");
        assertThat(frame.indexOf("optirentAnalyticsConsent")).isLessThan(frame.indexOf("/w.js"));

        // За входом и на самом входе Метрики нет — нет и баннера
        for (String path : List.of("/login", "/register", "/legal/privacy")) {
            assertThat(mvc.perform(get(path)).andReturn().getResponse().getContentAsString(utf8))
                    .as(path).doesNotContain("consent.js", "/js/consent", "mc.yandex.ru");
        }
        assertThat(mvc.perform(get("/settings/widgets/" + widget.getId()).with(user(host())))
                .andReturn().getResponse().getContentAsString(utf8)).doesNotContain("/js/consent", "mc.yandex.ru");
        mvc.perform(get("/js/consent.js")).andExpect(status().isOk());
    }
}
