package io.github.todosievnikolay.signalferry.web;

import io.github.todosievnikolay.signalferry.tenant.TenantPrincipal;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class OpenApiConfig {

    static {
        // filled in from the API key, not a request parameter
        SpringDocUtils.getConfig().addRequestWrapperToIgnore(TenantPrincipal.class);
    }

    @Bean
    OpenAPI openApi() {
        String scheme = "bearer";
        return new OpenAPI()
                .info(new Info().title("SignalFerry API").version("v1").description("""
                        Reliable webhook delivery. Use an API key as the bearer token for /v1 \
                        and the admin token for /admin."""))
                .components(new Components().addSecuritySchemes(scheme,
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer")))
                .addSecurityItem(new SecurityRequirement().addList(scheme));
    }
}
