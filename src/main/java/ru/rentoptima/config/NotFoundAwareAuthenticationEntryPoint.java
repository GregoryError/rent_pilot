package ru.rentoptima.config;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.io.IOException;

/**
 * Аноним на защищённый адрес: если такого адреса в приложении нет — 404, а не редирект на
 * вход. Иначе поисковик видит у несуществующей страницы 302 на /login и считает её
 * редиректом или мягкой 404, а не удалённой.
 * <p>
 * Настоящие закрытые разделы (кабинет, настройки, админка) по-прежнему ведут на вход:
 * для них в {@link RequestMappingHandlerMapping} есть обработчик.
 */
@Component
@RequiredArgsConstructor
public class NotFoundAwareAuthenticationEntryPoint implements AuthenticationEntryPoint {

    private final ObjectProvider<RequestMappingHandlerMapping> handlerMappings;
    private final AuthenticationEntryPoint login = new LoginUrlAuthenticationEntryPoint("/login");

    @Override
    public void commence(HttpServletRequest request, HttpServletResponse response,
                         AuthenticationException authException) throws IOException, ServletException {
        if (!hasHandler(request)) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        login.commence(request, response, authException);
    }

    /** Есть ли в приложении контроллер, который возьмётся за этот адрес. */
    boolean hasHandler(HttpServletRequest request) {
        RequestMappingHandlerMapping mapping = handlerMappings.getIfAvailable();
        if (mapping == null) return true;
        try {
            HandlerExecutionChain chain = mapping.getHandler(request);
            return chain != null;
        } catch (Exception e) {
            // Не смогли разобрать адрес — не превращаем реальную страницу в 404
            return true;
        }
    }
}
