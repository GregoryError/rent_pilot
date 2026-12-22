package ru.rentoptima.seo;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Картинки превью для соцсетей лежат на месте и все 1200×630 — так их объявляют og:image:width/height. */
class OgImagesTest {

    private static final List<String> PLATFORMS =
            List.of("avito", "cian", "sutochno", "ostrovok", "domclick", "yandex-puteshestviya");

    @Test
    void everyLandingPageHasItsImage() throws Exception {
        for (String path : SitePageModel.PAGE_IMAGES.values()) assertSize(path);
        assertSize(SitePageModel.DEFAULT_OG_IMAGE);
    }

    @Test
    void platformGuidesHaveImages() throws Exception {
        for (String slug : PLATFORMS) {
            SitePageModel.OgImage img = SitePageModel.platformImage(slug);
            assertThat(img).as(slug).isNotNull();
            assertSize(img.path());
        }
        assertThat(SitePageModel.platformImage("no-such-platform")).isNull();
    }

    private static void assertSize(String path) throws Exception {
        ClassPathResource file = new ClassPathResource("static" + path);
        assertThat(file.exists()).as(path).isTrue();
        try (InputStream in = file.getInputStream()) {
            BufferedImage img = ImageIO.read(in);
            assertThat(img.getWidth()).as(path).isEqualTo(SitePageModel.OG_WIDTH);
            assertThat(img.getHeight()).as(path).isEqualTo(SitePageModel.OG_HEIGHT);
        }
    }
}
