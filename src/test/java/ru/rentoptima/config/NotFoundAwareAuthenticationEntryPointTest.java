package ru.rentoptima.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.web.servlet.HandlerExecutionChain;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Несуществующий адрес: 404 вместо редиректа на вход")
class NotFoundAwareAuthenticationEntryPointTest {

    @SuppressWarnings("unchecked")
    private static NotFoundAwareAuthenticationEntryPoint entryPoint(RequestMappingHandlerMapping mapping) {
        ObjectProvider<RequestMappingHandlerMapping> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(mapping);
        return new NotFoundAwareAuthenticationEntryPoint(provider);
    }

    @Test
    @DisplayName("контроллера нет — 404")
    void unknownPathIsNotFound() throws Exception {
        RequestMappingHandlerMapping mapping = mock(RequestMappingHandlerMapping.class);
        when(mapping.getHandler(any())).thenReturn(null);
        MockHttpServletResponse response = new MockHttpServletResponse();

        entryPoint(mapping).commence(new MockHttpServletRequest("GET", "/net-takoy-stranicy"),
                response, new InsufficientAuthenticationException(""));

        assertThat(response.getStatus()).isEqualTo(404);
    }

    @Test
    @DisplayName("контроллер есть, но раздел закрыт — редирект на вход")
    void knownPathRedirectsToLogin() throws Exception {
        RequestMappingHandlerMapping mapping = mock(RequestMappingHandlerMapping.class);
        when(mapping.getHandler(any())).thenReturn(new HandlerExecutionChain(new Object()));
        MockHttpServletResponse response = new MockHttpServletResponse();

        entryPoint(mapping).commence(new MockHttpServletRequest("GET", "/calendar/grid"),
                response, new InsufficientAuthenticationException(""));

        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getRedirectedUrl()).endsWith("/login");
    }
}
