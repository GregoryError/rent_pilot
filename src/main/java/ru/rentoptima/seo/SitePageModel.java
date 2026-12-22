package ru.rentoptima.seo;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.ui.Model;
import org.springframework.web.servlet.resource.ResourceUrlProvider;
import ru.rentoptima.seo.SitePages.Page;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Общее для всех публичных страниц сайта: canonical, превью для соцсетей, хлебные крошки и
 * микроразметка. Им пользуются {@code SiteController} и предпросмотр статьи в админке
 * («Открыть как на сайте») — страница в предпросмотре собирается так же, как на сайте.
 */
@Component
public class SitePageModel {

    public static final String DEFAULT_OG_IMAGE = "/img/og-default.png";

    /** Размер всех картинок превью из {@code static/img}: 1200×630, как просят Telegram, VK и Facebook. */
    public static final int OG_WIDTH = 1200;
    public static final int OG_HEIGHT = 630;

    /**
     * Картинки превью посадочных страниц: заголовок страницы и её главный блок (шахматка, схема,
     * страница бронирования). Страницы не из списка получают общую. Исходники — снимки живых
     * блоков сайта, собранные в карточку; пересобрать — {@code tools/og-images}.
     */
    static final Map<String, String> PAGE_IMAGES = Map.of(
            SitePages.HOME, "/img/og/home.jpg",
            SitePages.CALENDAR, "/img/og/kalendar.jpg",
            SitePages.WIDGET, "/img/og/modul.jpg",
            SitePages.WIDGET_TILDA, "/img/og/modul.jpg",
            SitePages.SYNC, "/img/og/sinhronizaciya.jpg",
            SitePages.GUIDES, "/img/og/instrukcii.jpg",
            SitePages.ARTICLES, "/img/og/stati.jpg");

    /**
     * Картинка превью. Путь — от корня сайта; размер известен — {@code og:image:width/height},
     * без них Telegram и VK иногда показывают маленькую иконку вместо большой карточки.
     */
    public record OgImage(String path, int width, int height) {
        public static OgImage ofStatic(String path) {
            return new OgImage(path, OG_WIDTH, OG_HEIGHT);
        }
    }

    private final SiteSettings site;
    private final ResourceUrlProvider resourceUrls;

    public SitePageModel(SiteSettings site, ResourceUrlProvider resourceUrls) {
        this.site = site;
        this.resourceUrls = resourceUrls;
    }

    /** Картинка превью инструкции по площадке, если она есть в {@code static/img/og}. */
    public static OgImage platformImage(String slug) {
        String path = "/img/og/platform-" + slug + ".jpg";
        return new ClassPathResource("static" + path).exists() ? OgImage.ofStatic(path) : null;
    }

    /**
     * Кладёт в модель данные страницы и возвращает имя шаблона.
     *
     * @param ogImage изображение для превью на нашем сайте; null — картинка страницы или общая
     */
    public String fill(Page page, OgImage ogImage, Model model, HttpServletRequest request) {
        String path = page.path();
        // Адреса в разметке и canonical — от настоящего домена на prod, от адреса запроса вне его
        String base = site.canonical(request, "");
        boolean home = SitePages.HOME.equals(path);

        List<String> jsonLd = new ArrayList<>();
        if (home) {
            jsonLd.add(StructuredData.organization(base));
            jsonLd.add(StructuredData.website(base));
            jsonLd.add(StructuredData.softwareApplication(base, "/", page.description()));
        } else {
            jsonLd.add(StructuredData.breadcrumbs(base, SitePages.crumbs(page)));
        }
        if (!page.faq().isEmpty()) jsonLd.add(StructuredData.faqPage(page.faq()));

        model.addAttribute("page", page);
        model.addAttribute("baseUrl", base);
        model.addAttribute("ogType", "website");
        model.addAttribute("canonical", base + (home ? "/" : path));
        OgImage og = ogImage != null ? ogImage
                : OgImage.ofStatic(PAGE_IMAGES.getOrDefault(home ? SitePages.HOME : path, DEFAULT_OG_IMAGE));
        putImage(model, base, og, page.title());
        model.addAttribute("jsonLd", jsonLd);
        model.addAttribute("crumbs", home ? null : SitePages.crumbs(page));
        return "pages/site/" + page.template();
    }

    /** Общая картинка превью для страниц вне {@link SitePages} — правовых документов. */
    public void defaultImage(Model model, HttpServletRequest request, String alt) {
        putImage(model, site.canonical(request, ""), OgImage.ofStatic(DEFAULT_OG_IMAGE), alt);
    }

    private void putImage(Model model, String base, OgImage og, String alt) {
        model.addAttribute("ogImage", base + versioned(og.path()));
        model.addAttribute("ogImageWidth", og.width() > 0 ? og.width() : null);
        model.addAttribute("ogImageHeight", og.height() > 0 ? og.height() : null);
        model.addAttribute("ogImageType", og.path().endsWith(".png") ? "image/png" : "image/jpeg");
        model.addAttribute("ogImageAlt", alt);
    }

    /**
     * Адрес статики с хэшем содержимого ({@code /img/og/home-<md5>.jpg}): поменяли картинку —
     * поменялся адрес, и Telegram, VK и прочие при следующем разборе страницы берут новую,
     * а не свою копию. {@code /media/…} не трогаем: там ключ файла и так новый у каждой загрузки.
     */
    String versioned(String path) {
        if (!path.startsWith("/img/")) return path;
        String url = resourceUrls.getForLookupPath(path);
        return url != null ? url : path;
    }

    /** Добавляет готовую JSON-LD-строку к разметке, собранной {@link #fill}. */
    public void appendJsonLd(Model model, String jsonLd) {
        Object value = model.getAttribute("jsonLd");
        if (value instanceof List<?> list) {
            @SuppressWarnings("unchecked")
            List<String> items = (List<String>) list;
            items.add(jsonLd);
        }
    }
}
