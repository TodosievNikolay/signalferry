package io.github.todosievnikolay.signalferry.web;

import io.github.todosievnikolay.signalferry.tenant.TenantPrincipal;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.MapSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.responses.ApiResponses;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.tags.Tag;
import java.util.List;
import java.util.TreeMap;
import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;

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
                        Reliable webhook delivery: your application makes one call, SignalFerry signs the event and \
                        brings it to your customer's server.

                        **To begin**, create a consumer for your customer, add an endpoint with the address of their \
                        server, and send a message.

                        **Keys:** send an API key as the bearer token. You create it in the dashboard. The calls under \
                        `/admin` are for whoever runs this installation and need the admin token.

                        **Errors** are JSON of the type `application/problem+json` \
                        ([RFC 9457](https://www.rfc-editor.org/rfc/rfc9457)); `detail` says in words what is wrong.

                        **Lists** come in pages. As long as `nextCursor` is not null, there is another page: ask for it \
                        with `cursor`."""))
                .tags(List.of(
                        tag("Messages", "The events that you send"),
                        tag("Consumers", "Your customers who receive webhooks"),
                        tag("Endpoints", "The addresses that webhooks go to"),
                        tag("Sources", "Events that others send you, such as GitHub or Stripe, on their way to the same endpoints"),
                        tag("Deliveries", "What has become of every message at every endpoint"),
                        tag("Event types", "The events that your customers can choose from"),
                        tag("Notices", "What SignalFerry tells your own team, for example about a broken endpoint"),
                        tag("Portal", "Lets your customers manage their endpoints themselves"),
                        tag("Account", "API keys and what your account may use"),
                        tag("Activity", "Who has changed what"),
                        tag("Installation", "Only for whoever runs this installation, with the admin token")))
                .components(new Components()
                        .addSchemas(ApiDocumentation.PROBLEM, problem())
                        .addSecuritySchemes(scheme, new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer")))
                .addSecurityItem(new SecurityRequirement().addList(scheme));
    }

    private static Tag tag(String name, String description) {
        return new Tag().name(name).description(description);
    }

    private static Schema<?> problem() {
        return new ObjectSchema().description("What every error looks like.")
                .addProperty("title", new StringSchema().description("The name of the status"))
                .addProperty("status", new IntegerSchema().description("The same number as the status of the answer"))
                .addProperty("detail", new StringSchema().description("What is wrong, in words"))
                .addProperty("errors", new MapSchema().additionalProperties(new StringSchema())
                        .description("What is wrong with which field; only if fields are not valid"));
    }

    /** The success comes first and the errors follow by number, whoever has added them. */
    @Bean
    OpenApiCustomizer answers() {
        return api -> api.getPaths().forEach((path, item) -> {
            for (Operation operation : item.readOperations()) {
                ApiDocumentation.addError(operation, HttpStatus.UNAUTHORIZED, path.startsWith("/admin")
                        ? "The admin token is missing or wrong" : "The API key is missing, wrong or revoked");
                ApiResponses sorted = new ApiResponses();
                sorted.putAll(new TreeMap<>(operation.getResponses()));
                operation.setResponses(sorted);
            }
        });
    }
}
