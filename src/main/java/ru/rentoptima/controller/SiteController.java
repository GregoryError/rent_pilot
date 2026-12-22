package ru.rentoptima.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.server.ResponseStatusException;
import ru.rentoptima.guide.ArticleFeed;
import ru.rentoptima.guide.GuideEditor;
import ru.rentoptima.guide.GuidePageView;
import ru.rentoptima.guide.GuideRepository;
import ru.rentoptima.guide.RetiredGuides;
import ru.rentoptima.seo.SitePageModel;
import ru.rentoptima.seo.SitePages;

import java.security.Principal;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Публичный сайт: главная, посадочные страницы и инструкции. Тексты — в шаблонах
 * {@code pages/site/*}, заголовки, описания и вопросы — в {@link SitePages}; инструкции и
 * статьи — в базе ({@link GuideRepository}).
 */
@Controller
@RequiredArgsConstructor
public class SiteController {

    static final String DRAFT_NOTICE = "Черновик: страница не опубликована, её видит только администратор.";

    private final SitePageModel pageModel;
    private final GuideRepository guides;
    private final GuidePageView guideView;
    private final GuideEditor editor;
    private final ArticleFeed articleFeed;

    /** Аноним видит главную; вошедший хозяин сразу попадает в шахматку, как и раньше. */
    @GetMapping("/")
    public String home(Principal principal, Model model, HttpServletRequest request) {
        if (principal != null) return "redirect:/calendar/grid";
        return render(SitePages.HOME, model, request);
    }

    @GetMapping({SitePages.CALENDAR, SitePages.WIDGET, SitePages.WIDGET_TILDA, SitePages.SYNC, SitePages.GUIDES,
            SitePages.ARTICLES})
    public String landing(Model model, HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (SitePages.GUIDES.equals(path) || SitePages.SYNC.equals(path)) {
            // Ссылки на инструкции (/instrukcii, /sinhronizaciya): все опубликованные, в том числе
            // скрытые из поиска — они открываются
            List<GuideRepository.Guide> published = guides.published();
            model.addAttribute("platformPages", published.stream().filter(GuideRepository.Guide::isPlatform)
                    .map(SitePages::guidePage).toList());
            model.addAttribute("articles", published.stream().filter(g -> !g.isPlatform()).toList());
        }
        if (SitePages.ARTICLES.equals(path)) {
            model.addAttribute("feed", articleFeed.cards());
        }
        return render(path, model, request);
    }

    /**
     * Инструкция по площадке или статья. Черновик — 404 для всех, кроме администратора: ему
     * показывается рабочая копия с плашкой, закрытая от поиска.
     */
    @GetMapping(SitePages.GUIDES + "/{slug:[a-z][a-z0-9-]*}")
    public String guide(@PathVariable String slug, Model model, HttpServletRequest request,
                        HttpServletResponse response) {
        Optional<GuideRepository.Guide> found = guides.bySlug(slug);
        boolean admin = request.isUserInRole("ADMIN");
        // Снятые старые статьи: 301 на близкий материал. Администратор по-прежнему видит черновик.
        if (found.map(g -> !g.published() && !admin).orElse(true)) {
            Optional<String> moved = RetiredGuides.target(slug);
            if (moved.isPresent()) {
                // Относительный Location, как у остальных 301 в проекте: за nginx не превратится в http://
                response.setStatus(HttpServletResponse.SC_MOVED_PERMANENTLY);
                response.setHeader(HttpHeaders.LOCATION, moved.get());
                return null;
            }
        }
        GuideRepository.Guide g = found.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("related", related(g));
        if (g.published()) return guideView.render(g, null, model, request);
        if (!admin) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return guideView.render(editor.withDraft(g), DRAFT_NOTICE, model, request);
    }

    /** До трёх других опубликованных материалов: сначала того же вида, потом остальные. */
    private List<GuideRepository.Guide> related(GuideRepository.Guide current) {
        return guides.published().stream()
                .filter(GuideRepository.Guide::indexable)
                .filter(g -> g.id() != current.id())
                .sorted(Comparator.comparing((GuideRepository.Guide g) -> !g.kind().equals(current.kind()))
                        .thenComparingInt(GuideRepository.Guide::sortOrder))
                .limit(3)
                .toList();
    }

    private String render(String path, Model model, HttpServletRequest request) {
        SitePages.Page page = SitePages.find(path)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        return pageModel.fill(page, null, model, request);
    }
}
