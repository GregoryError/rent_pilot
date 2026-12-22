# Превью ссылок в мессенджерах и соцсетях + версии статики

Ветка: `feat/og-preview` от `main`. Миграций нет.

## Зачем

1. У посадочных и инструкций по площадкам в превью была одна общая картинка `og-default.png`. Теперь у каждой своя: заголовок страницы и её главный блок (шахматка, схема синхронизации, страница бронирования, список площадок, обложки статей). У статей — их обложка, как и раньше.
2. В превью не было размеров картинки. Telegram и VK без `og:image:width/height` иногда рисуют маленькую иконку вместо большой карточки. Добавлены `og:image:width`, `height`, `type`, `alt`, `secure_url`, `twitter:image:alt`.
3. Версии в адресах статики не работали. `spring.web.resources.chain` действует только на обработчики Spring Boot, а `StaticResourceCacheConfig` регистрирует свои, поэтому страницы получали `/css/site.css` без хэша, но с `Cache-Control: immutable` на год: после деплоя браузер мог год держать старые стили. Теперь `/css`, `/js`, `/img` отдаются с хэшем содержимого (`site-<md5>.css`), картинки превью тоже. Поменялся файл — поменялся адрес. Адреса без хэша по-прежнему открываются. `/w.js` и `/widget.js` — без хэша, как и раньше.

## Что меняется

- `config/StaticResourceCacheConfig` — цепочка с `VersionResourceResolver` (стратегия по содержимому) для `/css/**`, `/js/**`, `/img/**`.
- `application.yml` — `/img/**` в `chain.strategy.content.paths`.
- `seo/SitePageModel` — `OgImage` (путь + размер), `PAGE_IMAGES` (картинка посадочной), `platformImage(slug)`, адрес превью через `ResourceUrlProvider` (с хэшем), `defaultImage` для правовых страниц.
- `guide/GuidePageView` — размер обложки в превью; у инструкции по площадке без обложки — `platform-<slug>.jpg`.
- `controller/LegalController` — у правовых страниц появилось `og:image` (раньше не было вовсе).
- `fragments/site.html` — новые мета-теги картинки.
- `static/img/og/*.jpg` — 12 картинок 1200×630; `tools/og-images` — скрипты, которыми они собраны, и README.
- Тесты: `OgImagesTest` (картинки на месте, все 1200×630), в `WidgetBookingIntegrationTest` — og:image и CSS с хэшем.

## Проверено

Собрано, юнит-тесты 448/0 падений (143 интеграционных пропущены без docker). Локальный запуск с PostgreSQL: на всех посадочных, инструкциях, статьях и правовых страницах правильные `og:image` с размерами; CSS, JS и картинки с хэшем открываются (200, прежний Cache-Control), страницы без 4xx.

## После деплоя

1. Проверить теги: `curl -s https://optirent.ru/ | grep 'og:image'` — адрес вида `/img/og/home-<хэш>.jpg`.
2. Telegram кэширует превью ссылки. Для уже отправленных ссылок отправить их боту @WebpageBot, он обновит карточку. Новые ссылки подтянутся сами.
3. VK: https://vk.com/dev/pages.clearCache или просто подождать, Facebook/WhatsApp — https://developers.facebook.com/tools/debug/.
