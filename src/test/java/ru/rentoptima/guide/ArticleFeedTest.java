package ru.rentoptima.guide;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.rentoptima.seo.SitePages;
import ru.rentoptima.seo.StructuredData;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Лента статей /stati")
class ArticleFeedTest {

    private static GuideRepository.Guide guide(long id, String kind, LocalDateTime publishedAt, int order) {
        return new GuideRepository.Guide(id, kind, "s" + id, "Статья " + id, "Описание", "Текст", null,
                GuideRepository.PUBLISHED, false, order, null, publishedAt, publishedAt);
    }

    @Test
    @DisplayName("только статьи, новые сверху, без даты — в конце по порядку")
    void onlyArticlesNewestFirst() {
        LocalDateTime d = LocalDateTime.of(2026, 12, 10, 19, 0);
        List<GuideRepository.Guide> sorted = ArticleFeed.sorted(List.of(
                guide(1, GuideRepository.PLATFORM, d, 0),
                guide(2, GuideRepository.ARTICLE, d, 0),
                guide(3, GuideRepository.ARTICLE, null, 2),
                guide(4, GuideRepository.ARTICLE, d.plusDays(4), 0),
                guide(5, GuideRepository.ARTICLE, null, 1)));

        assertThat(sorted).extracting(GuideRepository.Guide::id).containsExactly(4L, 2L, 5L, 3L);
    }

    @Test
    @DisplayName("обложка без cover_image_id — первая картинка из текста")
    void firstImageFromBody() {
        String key = "0123456789abcdef0123456789abcdef";
        String md = "Текст\n\n![Шахматка](/media/guides/" + key + "-960.jpg)\n\n![Ещё](/media/guides/"
                + "ffffffffffffffffffffffffffffffff-480.jpg)";
        assertThat(ArticleFeed.firstImageKey(md)).contains(key);
        assertThat(ArticleFeed.firstImageKey("![чужая](https://example.com/a.jpg)")).isEmpty();
        assertThat(ArticleFeed.firstImageKey(null)).isEmpty();
    }

    @Test
    @DisplayName("крошки: статья под «Статьями», инструкция под «Инструкциями»")
    void crumbsByKind() {
        assertThat(SitePages.crumbs(SitePages.guidePage(guide(7, GuideRepository.ARTICLE, null, 0))))
                .extracting(StructuredData.Crumb::path).containsExactly("/", "/stati", "/instrukcii/s7");
        assertThat(SitePages.crumbs(SitePages.guidePage(guide(8, GuideRepository.PLATFORM, null, 0))))
                .extracting(StructuredData.Crumb::path).containsExactly("/", "/instrukcii", "/instrukcii/s8");
    }
}
