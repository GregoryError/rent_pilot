package ru.rentoptima.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.session.HttpSessionEventPublisher;
import org.springframework.security.web.header.writers.DelegatingRequestMatcherHeaderWriter;
import org.springframework.security.web.header.writers.frameoptions.XFrameOptionsHeaderWriter;
import org.springframework.security.web.util.matcher.AntPathRequestMatcher;
import org.springframework.security.web.util.matcher.NegatedRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import ru.rentoptima.admin.AdminGateFilter;
import ru.rentoptima.auth.ServiceLock;
import ru.rentoptima.auth.ServiceLockFilter;
import ru.rentoptima.security.AppUserDetailsService;

@EnableMethodSecurity(prePostEnabled = true)
@Configuration
@RequiredArgsConstructor
public class SecurityConfig {

    private final AppUserDetailsService userDetailsService;
    private final ServiceLock serviceLock;
    private final NotFoundAwareAuthenticationEntryPoint notFoundAwareEntryPoint;

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    public SessionRegistry sessionRegistry() {
        return new SessionRegistryImpl();
    }

    /** Сообщает реестру о закрытых сессиях (выход, истечение) — иначе он копил бы их. */
    @Bean
    public HttpSessionEventPublisher httpSessionEventPublisher() {
        return new HttpSessionEventPublisher();
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf
                        .ignoringRequestMatchers(
                                new AntPathRequestMatcher("/housekeeper/**"),
                                new AntPathRequestMatcher("/ical/**"),
                                // /api/** включает публичный API виджета: запросы идут с чужих
                                // сайтов и из фрейма, сессионной cookie там нет — токену взяться неоткуда
                                new AntPathRequestMatcher("/api/**")))
                // CORS публичного API виджета — по списку сайтов, разрешённых хозяином
                // (бин corsConfigurationSource из WidgetCorsConfig)
                .cors(Customizer.withDefaults())
                // Встраивание в iframe запрещено везде, кроме страницы виджета /b/{slug}/embed:
                // она сама отдаёт frame-ancestors со списком разрешённых сайтов
                .headers(headers -> headers
                        .frameOptions(frame -> frame.disable())
                        .addHeaderWriter(new DelegatingRequestMatcherHeaderWriter(
                                new NegatedRequestMatcher(new OrRequestMatcher(
                                        new AntPathRequestMatcher("/b/*/embed"),
                                        // фрейм превью в конструкторе: сам отдаёт SAMEORIGIN
                                        new AntPathRequestMatcher("/settings/widgets/*/frame"))),
                                new XFrameOptionsHeaderWriter(XFrameOptionsHeaderWriter.XFrameOptionsMode.DENY))))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                // публичный сайт: главная, посадочные, инструкции (SiteController)
                                "/",
                                "/kalendar-bronirovaniya",
                                "/modul-bronirovaniya",
                                "/modul-bronirovaniya/**",
                                "/sinhronizaciya",
                                "/instrukcii",
                                "/instrukcii/**",
                                "/stati",
                                "/login",
                                "/register",
                                "/forgot",
                                "/reset",
                                "/verify",
                                "/legal/**",
                                "/ical/**",
                                "/book/**",
                                "/b/**",
                                "/q/**",
                                "/f/**",
                                "/widget/**",
                                "/widget.js",
                                "/w.js",
                                "/fonts/**",
                                "/media/**",
                                "/libs/**",
                                "/css/**",
                                "/js/**",
                                "/webjars/**",
                                "/favicon.ico",
                                "/favicon.svg",
                                "/apple-touch-icon.png",
                                "/site.webmanifest",
                                "/icons/**",
                                "/img/**",
                                "/robots.txt",
                                "/sitemap.xml",
                                // файл ключа IndexNow: /<ключ>.txt
                                "/*.txt",
                                "/error/**",
                                "/feedback/**",
                                "/api/feedback/**",
                                "/api/widget/**",
                                "/housekeeper/**"
                        ).permitAll()
                        .requestMatchers("/admin", "/admin/**").hasRole("ADMIN")
                        .anyRequest().authenticated()
                )
                // Несуществующий адрес — 404, а не редирект на вход: поисковик должен
                // видеть удалённую страницу, а не «мягкую 404» через /login.
                .exceptionHandling(ex -> ex.authenticationEntryPoint(notFoundAwareEntryPoint))
                // /admin/** для всех, кроме ADMIN, — 404 (и анониму: без редиректа на вход)
                .addFilterBefore(new AdminGateFilter(), AuthorizationFilter.class)
                // «Сервис открыт» выключен: сессии хозяев гаснут на первом запросе (ServiceLock)
                .addFilterBefore(new ServiceLockFilter(serviceLock), AdminGateFilter.class)
                .formLogin(form -> form
                        .loginPage("/login")
                        .defaultSuccessUrl("/calendar/grid", true)
                        // Вход закрыт — любая неудача показывает объявление, а не «неверный пароль»:
                        // по ответу не понять, есть ли аккаунт и не администратор ли это
                        .failureHandler((request, response, e) -> response.sendRedirect(request.getContextPath()
                                + (serviceLock.loginOpen() ? "/login?error"
                                : "/login?closed" + ("1".equals(request.getParameter("admin")) ? "&admin=1" : ""))))
                        .permitAll()
                )
                // Реестр сессий: после смены или сброса пароля остальные сессии пользователя
                // завершаются (PasswordService.expireSessions). Число сессий не ограничено.
                .sessionManagement(session -> session
                        .maximumSessions(-1)
                        .sessionRegistry(sessionRegistry())
                        .expiredUrl("/login?expired"))
                .logout(logout -> logout
                        .logoutUrl("/logout")
                        .logoutSuccessUrl("/login?logout")
                        .permitAll()
                )
                .userDetailsService(userDetailsService);

        return http.build();
    }
}
