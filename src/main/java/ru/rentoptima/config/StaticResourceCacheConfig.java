package ru.rentoptima.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.CacheControl;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.VersionResourceResolver;

import java.time.Duration;

/**
 * Кэш статики. Spring Security по умолчанию ставит {@code no-store} на всё, из-за чего
 * хэшированные CSS/JS, шрифты и картинки перезапрашивались при каждом переходе.
 * <p>
 * Заголовок задаётся на уровне отдачи ресурса, а не фильтром: на 404 обработчик ресурса
 * до заголовка не доходит, и битый адрес не залипает в браузере на год. Картинки из
 * {@code /media/} отдают контроллеры — у них свой кэш на год.
 * <p>
 * {@code /css}, {@code /js} и {@code /img} отдаются с хэшем содержимого в имени
 * ({@code site-<md5>.css}): адреса в шаблонах через {@code @{…}} получают его сами, а превью
 * для соцсетей берёт его у {@code ResourceUrlProvider}. Поменялся файл — поменялся адрес, и
 * браузер, Telegram и прочие кэши берут новую версию. Адрес без хэша тоже открывается.
 * Цепочку нужно задать здесь: свойство {@code spring.web.resources.chain} действует только на
 * обработчики самого Spring Boot, а наши регистрации ниже их перекрывают.
 */
@Configuration
public class StaticResourceCacheConfig implements WebMvcConfigurer, Ordered {

    private static final CacheControl YEAR = CacheControl.maxAge(Duration.ofDays(365)).cachePublic().immutable();
    private static final CacheControl MONTH = CacheControl.maxAge(Duration.ofDays(30)).cachePublic();
    private static final CacheControl FIVE_MINUTES = CacheControl.maxAge(Duration.ofMinutes(5)).cachePublic();
    private static final CacheControl DAY = CacheControl.maxAge(Duration.ofDays(1)).cachePublic();

    /** CSS и JS отдаются с хэшем содержимого в имени — их можно кэшировать навсегда. */
    private static final String STATIC = "classpath:/static/";

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/css/**").addResourceLocations(STATIC + "css/").setCacheControl(YEAR)
                .resourceChain(true).addResolver(contentVersions());
        registry.addResourceHandler("/js/**").addResourceLocations(STATIC + "js/").setCacheControl(YEAR)
                .resourceChain(true).addResolver(contentVersions());
        registry.addResourceHandler("/fonts/**").addResourceLocations(STATIC + "fonts/").setCacheControl(MONTH);
        registry.addResourceHandler("/img/**").addResourceLocations(STATIC + "img/").setCacheControl(MONTH)
                .resourceChain(true).addResolver(contentVersions());
        registry.addResourceHandler("/icons/**").addResourceLocations(STATIC + "icons/").setCacheControl(MONTH);
        registry.addResourceHandler("/libs/**").addResourceLocations(STATIC + "libs/").setCacheControl(MONTH);
        // Скрипты вставляют на чужие сайты: обновление не должно ждать год
        registry.addResourceHandler("/w.js", "/widget.js")
                .addResourceLocations(STATIC).setCacheControl(FIVE_MINUTES);
        registry.addResourceHandler("/favicon.ico", "/favicon.svg", "/apple-touch-icon.png", "/site.webmanifest")
                .addResourceLocations(STATIC).setCacheControl(DAY);
    }

    private static VersionResourceResolver contentVersions() {
        return new VersionResourceResolver().addContentVersionStrategy("/**");
    }

    /** Регистрируемся после автонастройки Spring Boot, чтобы наши заголовки были последними. */
    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
