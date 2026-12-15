package ru.rentoptima.seo;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Индексация: X-Robots-Tag, robots.txt и слэш на конце адреса")
class SeoFilterTest {

    private static SiteSettings site(String environment) {
        return new SiteSettings(environment, "https://optirent.ru/", "", "", "abcdef0123456789", "");
    }

    private static MockHttpServletResponse get(String environment, String path) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
        MockHttpServletResponse response = new MockHttpServletResponse();
        new SeoFilter(site(environment), null).doFilter(request, response, new MockFilterChain());
        return response;
    }

    @Test
    @DisplayName("staging и запуск без переменной закрыты целиком, включая статику и страницы бронирования")
    void nonProductionIsClosedEverywhere() throws Exception {
        for (String env : new String[]{"staging", "dev", "", "partner"}) {
            for (String path : new String[]{"/", "/b/loft", "/css/core.css", "/legal/privacy", "/login",
                    "/robots.txt", "/media/widget/a.jpg", "/api/widget/loft/config"}) {
                assertThat(get(env, path).getHeader(SeoFilter.HEADER)).as(env + " " + path)
                        .isEqualTo("noindex, nofollow");
            }
            assertThat(SeoController.robotsTxt(site(env))).contains("User-agent: *\nDisallow: /\n")
                    .doesNotContain("Sitemap");
        }
    }

    @Test
    @DisplayName("prod: открыты главная, правовые, /b/<slug> и файлы; всё остальное закрыто")
    void productionOpensOnlyPublicPages() throws Exception {
        for (String path : new String[]{"/", "/b/loft", "/legal/privacy", "/css/core.css", "/w.js",
                "/media/widget/a-960.webp", "/robots.txt", "/sitemap.xml", "/llms.txt", "/favicon.ico",
                "/book/secret", "/widget/secret"}) {
            assertThat(get("prod", path).getHeader(SeoFilter.HEADER)).as(path).isNull();
        }
        for (String path : new String[]{"/login", "/register", "/dashboard", "/calendar/grid", "/settings/widgets/1",
                "/b/loft/embed", "/api/widget/loft/config", "/q/abc1234", "/f/abc1234", "/feedback/abc",
                "/ical/secret.ics", "/housekeeper/abc", "/onboarding/step", "/feedback-admin",
                "/verify-email", "/no-such-page"}) {
            assertThat(get("prod", path).getHeader(SeoFilter.HEADER)).as(path).isEqualTo("noindex, nofollow");
        }
    }

    @Test
    @DisplayName("адрес со слэшем на конце — 301 на адрес без него, параметры сохраняются")
    void trailingSlashRedirects() throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/b/loft/");
        request.setQueryString("checkin=2026-11-13");
        MockHttpServletResponse response = new MockHttpServletResponse();
        new SeoFilter(site("prod"), null).doFilter(request, response, new MockFilterChain());

        assertThat(response.getStatus()).isEqualTo(301);
        assertThat(response.getHeader("Location")).isEqualTo("/b/loft?checkin=2026-11-13");
        assertThat(get("prod", "/").getStatus()).isEqualTo(200);

        // отправку формы не перенаправляем: редирект потерял бы её тело
        MockHttpServletResponse post = new MockHttpServletResponse();
        new SeoFilter(site("prod"), null).doFilter(new MockHttpServletRequest("POST", "/login/"), post, new MockFilterChain());
        assertThat(post.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("robots.txt на prod: служебное закрыто, Clean-param и Sitemap на месте")
    void productionRobots() {
        String robots = SeoController.robotsTxt(site("prod"));

        assertThat(robots).contains("Disallow: /api/\n", "Disallow: /q/\n", "Disallow: /f/\n",
                "Disallow: /b/*/embed\n", "Disallow: /widget/\n", "Disallow: /feedback\n", "Disallow: /ical/\n",
                "Disallow: /login\n", "Disallow: /register\n", "Disallow: /settings\n",
                "Disallow: /onboarding/\n", "Disallow: /feedback-admin/\n", "Disallow: /verify-email\n");
        assertThat(robots).doesNotContain("Disallow: /\n", "Disallow: /b/\n", "Disallow: /media", "Disallow: /legal");
        // ИИ-боты в той же группе, что и *: общие Disallow действуют и на них
        assertThat(robots).startsWith("User-agent: *\nUser-agent: GPTBot\n")
                .contains("User-agent: ClaudeBot\n", "User-agent: PerplexityBot\n", "User-agent: YandexAdditional\n");
        assertThat(robots.indexOf("User-agent: YandexAdditional")).isLessThan(robots.indexOf("Disallow: /api/"));
        assertThat(robots.split("User-agent: \\*", -1)).hasSize(2);
        assertThat(robots).contains("Clean-param: utm_source&utm_medium&utm_campaign&utm_content&utm_term"
                + "&promo&checkin&checkout&guests&adults&children&pets&lang&yclid&gclid\n");
        assertThat(robots).endsWith("Sitemap: https://optirent.ru/sitemap.xml\n");
        // Яндекс читает не больше 500 символов в строке Clean-param
        assertThat(robots.lines().filter(l -> l.startsWith("Clean-param")).findFirst().orElseThrow().length())
                .isLessThan(500);
    }

    @Test
    @DisplayName("ключ IndexNow: только 8–128 символов из латиницы, цифр и дефиса")
    void indexNowKey() {
        assertThat(IndexNowService.validKey("abcdef0123456789")).isTrue();
        assertThat(IndexNowService.validKey("short")).isFalse();
        assertThat(IndexNowService.validKey("with space 123456")).isFalse();
        assertThat(IndexNowService.validKey("../etc/passwd")).isFalse();
        assertThat(IndexNowService.validKey("")).isFalse();
        assertThat(IndexNowService.validKey(null)).isFalse();
    }

    @Test
    @DisplayName("llms.txt: описание сервиса и разделы со ссылками и описаниями, пустой раздел не выводится")
    void llmsTxt() {
        String txt = SeoController.llmsTxt("https://optirent.ru", SitePages.indexed(),
                java.util.List.of(new SitePages.Page("/instrukcii/avito", null, "Авито", "Как подключить Авито.",
                        "Авито", null, null, true, java.util.List.of())),
                java.util.List.of());

        assertThat(txt).startsWith("# OptiRent (ОптиРент)\n\n> ")
                .contains("## Основные страницы\n\n- [Главная](https://optirent.ru/): ",
                        "- [Модуль бронирования](https://optirent.ru/modul-bronirovaniya): ",
                        "## Инструкции и статьи\n\n- [Авито](https://optirent.ru/instrukcii/avito): Как подключить Авито.\n")
                .doesNotContain("## Правовые документы");
    }
}
