package io.github.todosievnikolay.signalferry.portal;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param session   how long somebody stays in the portal after opening a link
 * @param endpoints how many endpoints a consumer can have before the portal refuses to add another one; the tenant
 *                  itself can add more. Without it, one customer could use up the limit of the whole tenant
 */
@Validated
@ConfigurationProperties("signalferry.portal")
public record PortalProperties(@NotNull Duration session, @Min(1) int endpoints) {
}
