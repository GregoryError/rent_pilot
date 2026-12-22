package ru.rentoptima.guide;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.ui.Model;
import ru.rentoptima.onboarding.PlatformGuides;
import ru.rentoptima.seo.SitePageModel;
import ru.rentoptima.seo.SitePages;
import ru.rentoptima.seo.StructuredData;

import java.time.LocalDate;

/**
 * Страница {@code /instrukcii/<slug>} — инструкция по площадке или статья. Один шаблон на оба
 * вида: у площадки сверху шаги из структурных полей (те же, что видит мастер), под ними текст
 * статьи; у статьи — только текст. Тем же методом рисуется предпросмотр рабочей копии в админке.
 */
@Component
public class GuidePageView {

    public static final String TEMPLATE = "instrukciya";

    private final GuideMarkdown markdown;
    private final GuideImages images;
    private final SitePageModel pageModel;

    public GuidePageView(GuideMarkdown markdown, GuideImages images, SitePageModel pageModel) {
        this.markdown = markdown;
        this.images = images;
        this.pageModel = pageModel;
    }

    /**
     * @param g      что показать: опубликованная строка или рабочая копия поверх неё
     * @param notice плашка над заголовком (черновик, предпросмотр); null — нет
     */
    public String render(GuideRepository.Guide g, String notice, Model model, HttpServletRequest request) {
        GuideMarkdown.Rendered body = markdown.render(g.body());
        PlatformGuides.Platform platform = null;
        if (g.isPlatform() && g.platform() != null) {
            try {
                platform = PlatformGuides.parse(g.slug(), g.sortOrder(), g.platform());
            } catch (IllegalStateException e) {
                // в рабочей копии может не быть названия площадки — тогда шагов нет, только текст
            }
        }
        SitePages.Page page = SitePages.guidePage(g);
        // В предпросмотре и у черновика — закрыто от поиска, даже если опубликованная версия открыта
        if (notice != null) page = new SitePages.Page(page.path(), page.template(), page.title(), page.description(),
                page.name(), page.parent(), page.lastmod(), false, page.faq());

        model.addAttribute("guide", g);
        model.addAttribute("platform", platform);
        if (platform != null) {
            // «обычно до получаса» читается как есть, «10–60 минут» нужен предлог
            model.addAttribute("refresh", Character.isDigit(platform.refresh().charAt(0))
                    ? "раз в " + platform.refresh() : platform.refresh());
            model.addAttribute("fromShot", PlatformGuides.imageUrl(platform.fromPlatform().screenshot()));
            model.addAttribute("toShot", PlatformGuides.imageUrl(platform.toPlatform().screenshot()));
        }
        model.addAttribute("bodyHtml", body.html());
        model.addAttribute("toc", body.toc());
        model.addAttribute("notice", notice);
        model.addAttribute("preview", notice != null);
        String view = pageModel.fill(page, ogImage(g, body), model, request);

        // Статья: OpenGraph article и Article-разметка — даты, раздел, автор-организация
        String base = (String) model.getAttribute("baseUrl");
        String canonical = (String) model.getAttribute("canonical");
        String image = (String) model.getAttribute("ogImage");
        LocalDate published = g.publishedAt() == null ? null : g.publishedAt().toLocalDate();
        LocalDate modified = g.updatedAt() == null ? null : g.updatedAt().toLocalDate();
        String section = g.isPlatform() ? "Инструкции по площадкам" : "Статьи";
        model.addAttribute("ogType", "article");
        model.addAttribute("articleSection", section);
        model.addAttribute("publishedAt", published == null ? null : published.toString());
        model.addAttribute("modifiedAt", modified == null ? null : modified.toString());
        pageModel.appendJsonLd(model, StructuredData.article(base, canonical, g.title(), g.description(), image,
                published, modified, section));
        return view;
    }

    /**
     * Превью для соцсетей: обложка, иначе первое изображение текста, иначе карточка площадки
     * (у инструкций), иначе общее.
     */
    private SitePageModel.OgImage ogImage(GuideRepository.Guide g, GuideMarkdown.Rendered body) {
        if (g.coverImageId() != null) {
            var cover = images.byId(g.coverImageId());
            if (cover.isPresent()) return largest(cover.get());
        }
        if (body.firstImage() != null) {
            return GuideImages.keyOf(body.firstImage()).flatMap(images::byKey).map(GuidePageView::largest)
                    .orElse(new SitePageModel.OgImage(body.firstImage(), 0, 0));
        }
        return g.isPlatform() ? SitePageModel.platformImage(g.slug()) : null;
    }

    /** Самый большой вариант загруженной картинки и его размер. */
    private static SitePageModel.OgImage largest(GuideImages.Image img) {
        int w = img.widths().get(img.widths().size() - 1);
        int h = img.width() > 0 ? Math.round((float) img.height() * w / img.width()) : 0;
        return new SitePageModel.OgImage(img.largest(), w, h);
    }
}
