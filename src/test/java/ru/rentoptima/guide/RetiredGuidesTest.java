package ru.rentoptima.guide;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RetiredGuidesTest {

    @Test
    void oldIcalArticleGoesToNewOne() {
        assertThat(RetiredGuides.target("chto-takoe-ical")).contains("/instrukcii/ical-prostymi-slovami");
    }

    @Test
    void otherRetiredArticlesGoToFeed() {
        assertThat(RetiredGuides.target("nalogi-posutochnaya-arenda")).contains("/stati");
    }

    @Test
    void currentArticlesAreNotRedirected() {
        assertThat(RetiredGuides.target("ical-prostymi-slovami")).isEmpty();
        assertThat(RetiredGuides.target("avito")).isEmpty();
    }
}
