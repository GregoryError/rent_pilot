package ru.rentoptima.seo;

import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.server.ResponseStatusException;
import ru.rentoptima.legal.LegalDocuments;
import ru.rentoptima.repository.BookingWidgetRepository;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

/** robots.txt, sitemap.xml, llms.txt и файл ключа IndexNow. Всё собирается на лету, по окружению. */
@Controller
@RequiredArgsConstructor
public class SeoController {

    /** Параметры, которые не меняют содержимое страницы: Яндекс склеит такие адреса в один. */
    static final List<String> CLEAN_PARAMS = List.of(
            "utm_source", "utm_medium", "utm_campaign", "utm_content", "utm_term",
            "promo", "checkin", "checkout", "guests", "adults", "children", "pets", "lang",
            "yclid", "gclid");

    /** Всё, что за входом, служебное и с данными гостей. Правило — префикс адреса. */
    static final List<String> DISALLOW = List.of(
            "/api/", "/q/", "/f/", "/b/*/embed", "/widget/", "/feedback", "/ical/", "/housekeeper/",
            "/login", "/register", "/logout", "/welcome", "/error", "/forgot", "/reset", "/account/",
            "/dashboard", "/calendar", "/bookings/", "/settings", "/pricing", "/expenses",
            "/staff", "/chat", "/import", "/admin/", "/onboarding/", "/feedback-admin/", "/verify-email");

    /**
     * Поисковые и ИИ-боты, которые названы в robots.txt явно. Они стоят в одной группе с
     * {@code *}: отдельная группа заставила бы бота забыть общие Disallow. Явное имя страхует
     * от случайного закрытия, если общее правило когда-нибудь поменяют.
     */
    static final List<String> AI_BOTS = List.of(
            "GPTBot", "OAI-SearchBot", "ChatGPT-User", "ClaudeBot", "Claude-SearchBot", "Claude-User",
            "PerplexityBot", "Perplexity-User", "Google-Extended", "Applebot-Extended", "YandexAdditional");

    private static final MediaType TEXT = new MediaType("text", "plain", StandardCharsets.UTF_8);
    private static final MediaType XML = new MediaType("application", "xml", StandardCharsets.UTF_8);

    private final SiteSettings site;
    private final BookingWidgetRepository widgetRepo;
    private final ru.rentoptima.guide.GuideRepository guides;
    private final LegalDocuments legal;

    @GetMapping("/robots.txt")
    public ResponseEntity<String> robots() {
        return ResponseEntity.ok().contentType(TEXT)
                .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
                .body(robotsTxt(site));
    }

    static String robotsTxt(SiteSettings site) {
        if (!site.isProduction()) {
            return "# " + site.getEnvironment() + ": не для поиска\nUser-agent: *\nDisallow: /\n";
        }
        StringBuilder sb = new StringBuilder("User-agent: *\n");
        AI_BOTS.forEach(b -> sb.append("User-agent: ").append(b).append('\n'));
        DISALLOW.forEach(p -> sb.append("Disallow: ").append(p).append('\n'));
        sb.append("Clean-param: ").append(String.join("&", CLEAN_PARAMS)).append('\n');
        sb.append('\n').append("Sitemap: ").append(site.getBaseUrl()).append("/sitemap.xml\n");
        return sb.toString();
    }

    /**
     * Карта сайта для языковых моделей (llmstxt.org): что такое OptiRent и какие страницы
     * читать. Собирается из тех же источников, что sitemap.xml, поэтому не устаревает.
     * Вне prod — 404: staging не должен попасть ни в поиск, ни в ответы ИИ.
     */
    @GetMapping("/llms.txt")
    public ResponseEntity<String> llms() {
        if (!site.isProduction()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        List<SitePages.Page> articles = guides.published().stream()
                .filter(ru.rentoptima.guide.GuideRepository.Guide::indexable)
                .map(g -> new SitePages.Page(g.path(), null, g.title(), g.description(), g.title(),
                        null, null, true, List.of()))
                .toList();
        List<SitePages.Page> docs = new java.util.ArrayList<>();
        for (String slug : List.of(LegalDocuments.PRIVACY, LegalDocuments.TERMS, LegalDocuments.COOKIES)) {
            legal.current(slug).ifPresent(d ->
                    docs.add(new SitePages.Page(d.path(), null, d.title(), null, d.title(), null, null, true, List.of())));
        }
        return ResponseEntity.ok().contentType(new MediaType("text", "markdown", StandardCharsets.UTF_8))
                .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
                .body(llmsTxt(site.getBaseUrl(), SitePages.indexed(), articles, docs));
    }

    static String llmsTxt(String baseUrl, List<SitePages.Page> pages, List<SitePages.Page> articles,
                          List<SitePages.Page> docs) {
        StringBuilder sb = new StringBuilder("# OptiRent (ОптиРент)\n\n")
                .append("> Бесплатный сервис для посуточной аренды: синхронизация календарей Авито, Циан, ")
                .append("Суточно, Островка, DomClick и Яндекс Путешествий по iCal, шахматка занятости и ")
                .append("модуль прямого бронирования без комиссии.\n\n")
                .append("Для частных хозяев и небольших хостов. Платных тарифов, рекламы и комиссии с броней нет. ")
                .append("OptiRent синхронизирует только занятость дат; цены на площадках не меняет, ")
                .append("рекомендации по ценам только подсказывают. Модуль бронирования работает по ссылке ")
                .append("и встраивается в сайт, в том числе на Tilda и Wix; онлайн-оплаты в нём пока нет. ")
                .append("Имена гостей хранятся сокращённо, до инициала.\n");
        section(sb, "Основные страницы", baseUrl, pages);
        section(sb, "Инструкции и статьи", baseUrl, articles);
        section(sb, "Правовые документы", baseUrl, docs);
        return sb.toString();
    }

    private static void section(StringBuilder sb, String title, String baseUrl, List<SitePages.Page> pages) {
        if (pages.isEmpty()) return;
        sb.append("\n## ").append(title).append("\n\n");
        for (SitePages.Page p : pages) {
            sb.append("- [").append(p.name()).append("](").append(baseUrl).append(p.path()).append(')');
            if (p.description() != null && !p.description().isBlank()) {
                sb.append(": ").append(p.description().strip());
            }
            sb.append('\n');
        }
    }

    @GetMapping("/sitemap.xml")
    public ResponseEntity<String> sitemap() {
        StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
                .append("<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">\n");
        // Вне prod карта пустая: индексировать там нечего
        if (site.isProduction()) {
            for (SitePages.Page p : SitePages.indexed()) {
                url(sb, p.path(), p.lastmod().toString());
            }
            // Инструкции и статьи: опубликованные и не скрытые из поиска
            for (ru.rentoptima.guide.GuideRepository.Guide g : guides.published()) {
                if (g.indexable()) url(sb, g.path(), SitePages.guidePage(g).lastmod().toString());
            }
            for (BookingWidgetRepository.SitemapEntry w : widgetRepo.findForSitemap()) {
                url(sb, "/b/" + w.getSlug(), w.getUpdatedAt().toLocalDate().toString());
            }
            // Правовые документы: текущие редакции открыты поиску и связаны из подвала
            for (String slug : List.of(LegalDocuments.PRIVACY, LegalDocuments.TERMS, LegalDocuments.COOKIES)) {
                legal.current(slug).ifPresent(doc -> {
                    java.time.LocalDate lastmod = doc.effectiveDate() != null ? doc.effectiveDate()
                            : doc.createdAt() != null ? doc.createdAt().toLocalDate() : java.time.LocalDate.now();
                    url(sb, doc.path(), lastmod.toString());
                });
            }
        }
        sb.append("</urlset>\n");
        return ResponseEntity.ok().contentType(XML)
                .cacheControl(CacheControl.maxAge(Duration.ofHours(1)).cachePublic())
                .body(sb.toString());
    }

    private void url(StringBuilder sb, String path, String lastmod) {
        // Адреса состоят из латиницы, цифр, дефиса и слэша — экранировать в XML нечего
        sb.append("  <url><loc>").append(site.getBaseUrl()).append(path).append("</loc>")
                .append("<lastmod>").append(lastmod).append("</lastmod></url>\n");
    }

    /** Файл ключа IndexNow: {@code /<ключ>.txt} с самим ключом внутри. Любое другое имя — 404. */
    @GetMapping("/{name:[A-Za-z0-9-]{8,128}}.txt")
    public ResponseEntity<String> indexNowKey(@PathVariable String name) {
        String key = site.getIndexNowKey();
        if (!IndexNowService.validKey(key) || !key.equals(name)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return ResponseEntity.ok().contentType(TEXT).body(key);
    }
}
