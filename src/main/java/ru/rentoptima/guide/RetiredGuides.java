package ru.rentoptima.guide;

import java.util.Map;
import java.util.Optional;

/**
 * Статьи, снятые с публикации 22.12.2026, когда ленту /stati заменили статьями с Дзена.
 * Старые адреса были в индексе поисковиков и в ссылках с Дзена, поэтому вместо 404
 * отдаём 301 на самый близкий по теме материал.
 * <p>
 * Редирект срабатывает, только если по адресу нет опубликованной статьи: если старую
 * статью опубликуют снова, она откроется как обычно.
 */
public final class RetiredGuides {

    private static final Map<String, String> TARGETS = Map.of(
            "chto-takoe-ical", "/instrukcii/ical-prostymi-slovami",
            "dvojnaya-bron-posutochno", "/sinhronizaciya",
            "kak-rasschitat-cenu-posutochno", "/stati",
            "kak-sdat-kvartiru", "/stati",
            "nalogi-posutochnaya-arenda", "/stati",
            "podgotovka-kvartiry-k-zaezdu", "/stati");

    private RetiredGuides() {
    }

    /** Куда вести со старого адреса {@code /instrukcii/<slug>}, если он в списке. */
    public static Optional<String> target(String slug) {
        return Optional.ofNullable(TARGETS.get(slug));
    }
}
