package io.github.todosievnikolay.signalferry.account;

import jakarta.validation.constraints.NotNull;
import java.net.URI;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * @param publicUrl where people open the dashboard. It is a setting and not taken from the request, because an
 *                  attacker could put his own host into the Host header and so into an invitation link
 * @param signup    whether strangers may create a tenant of their own
 */
@Validated
@ConfigurationProperties("signalferry.dashboard")
public record DashboardProperties(@NotNull URI publicUrl, boolean signup) {

    public boolean https() {
        return "https".equalsIgnoreCase(publicUrl.getScheme());
    }

    public String link(String path) {
        String base = publicUrl.toString();
        return (base.endsWith("/") ? base.substring(0, base.length() - 1) : base) + path;
    }
}
