package io.github.todosievnikolay.signalferry.tenant;

import io.github.todosievnikolay.signalferry.web.ApiDocumentation;
import io.github.todosievnikolay.signalferry.web.ForbiddenException;
import io.swagger.v3.oas.models.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Arrays;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Compares the rights of the key with {@link NeedsRight}, before anything of the request is read. */
@Configuration(proxyBeanMethods = false)
class KeyRightCheck implements WebMvcConfigurer, HandlerInterceptor, OperationCustomizer {

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(this).addPathPatterns("/v1/**");
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (handler instanceof HandlerMethod method && !caller().may(method.getMethodAnnotation(NeedsRight.class))) {
            throw new ForbiddenException("this API key may not do that. " + rule(method));
        }
        return true;
    }

    private static TenantPrincipal caller() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof TenantPrincipal caller) {
            return caller;
        }
        throw new IllegalStateException("the API was called without a key");
    }

    /** The documentation of every call says what it needs. */
    @Override
    public Operation customize(Operation operation, HandlerMethod method) {
        if (Arrays.stream(method.getMethodParameters()).anyMatch(it -> it.getParameterType() == TenantPrincipal.class)) {
            String text = operation.getDescription();
            operation.setDescription((text == null || text.isEmpty() ? "" : text + "\n\n") + rule(method));
            NeedsRight needed = method.getMethodAnnotation(NeedsRight.class);
            if (needed == null || needed.value().length > 0) {
                ApiDocumentation.addError(operation, HttpStatus.FORBIDDEN, "The API key does not have the right to do this");
            }
        }
        return operation;
    }

    private static String rule(HandlerMethod method) {
        @Nullable NeedsRight needed = method.getMethodAnnotation(NeedsRight.class);
        if (needed == null) {
            return "It needs a key without limits.";
        }
        return needed.value().length == 0 ? "Every key may do it." : "It needs a key with the right "
                + Arrays.stream(needed.value()).map(KeyRight::name).collect(Collectors.joining(" or ")) + ".";
    }
}
