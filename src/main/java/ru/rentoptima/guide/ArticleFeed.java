package ru.rentoptima.guide;

import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Лента статей {@code /stati}: опубликованные статьи (без инструкций по площадкам), новые
 * сверху, с обложкой. Обложка — {@code cover_image_id}, иначе первая картинка из текста.
 */
@Service
public class ArticleFeed {

    /** Первая картинка из текста статьи: {@code ![...](/media/guides/<ключ>-<ширина>.jpg)}. */
    private static final Pattern FIRST_IMAGE = Pattern.compile(
            Pattern.quote(GuideImages.MEDIA_PATH) + "([0-9a-f]{32})-\\d{2,4}\\.(?:jpg|webp)");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.forLanguageTag("ru"));

    /**
     * Карточка ленты. {@code cover} может быть null — тогда карточка без картинки;
     * {@code date} — дата публикации для людей, {@code dateIso} — для {@code <time datetime>}.
     */
    public record Card(String path, String title, String description, GuideImages.Image cover,
                       String date, String dateIso) {}

    private final GuideRepository guides;
    private final GuideImages images;

    public ArticleFeed(GuideRepository guides, GuideImages images) {
        this.guides = guides;
        this.images = images;
    }

    /** Все опубликованные статьи, в том числе скрытые из поиска: они открываются по ссылке. */
    public List<Card> cards() {
        return sorted(guides.published()).stream().map(this::card).toList();
    }

    /** Несколько свежих статей для блока на главной. */
    public List<Card> latest(int limit) {
        return sorted(guides.published()).stream().limit(limit).map(this::card).toList();
    }

    /** Новые сверху; без даты публикации — в конце, по порядку из админки. */
    static List<GuideRepository.Guide> sorted(List<GuideRepository.Guide> published) {
        return published.stream()
                .filter(g -> !g.isPlatform())
                .sorted(Comparator.comparing(GuideRepository.Guide::publishedAt,
                                Comparator.nullsLast(Comparator.<LocalDateTime>reverseOrder()))
                        .thenComparingInt(GuideRepository.Guide::sortOrder))
                .toList();
    }

    private Card card(GuideRepository.Guide g) {
        LocalDateTime at = g.publishedAt();
        return new Card(g.path(), g.title(), g.description(), cover(g).orElse(null),
                at == null ? null : DATE.format(at), at == null ? null : at.toLocalDate().toString());
    }

    private Optional<GuideImages.Image> cover(GuideRepository.Guide g) {
        if (g.coverImageId() != null) {
            Optional<GuideImages.Image> cover = images.byId(g.coverImageId());
            if (cover.isPresent()) return cover;
        }
        return firstImageKey(g.body()).flatMap(images::byKey);
    }

    static Optional<String> firstImageKey(String markdown) {
        if (markdown == null) return Optional.empty();
        Matcher m = FIRST_IMAGE.matcher(markdown);
        return m.find() ? Optional.of(m.group(1)) : Optional.empty();
    }
}
