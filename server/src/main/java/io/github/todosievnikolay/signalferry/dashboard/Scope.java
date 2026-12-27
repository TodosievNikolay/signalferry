package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.portal.PortalUser;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Whose data a page may show, and where its neighbours are. The pages for endpoints and deliveries exist once and serve
 * two groups: a team, which works for all of its consumers, and in the portal a customer, which sees only itself.
 * {@link PageFrame} creates the scope before every page and every action.
 *
 * @param consumer the only consumer that this request is about, or null for all consumers of the tenant
 * @param customer null in the dashboard
 */
public record Scope(UUID tenantId, @Nullable String consumer, @Nullable PortalUser customer) {

    static Scope of(PortalUser user) {
        return new Scope(user.tenantId(), user.consumerKey(), user);
    }

    public boolean portal() {
        return customer != null;
    }

    /** Only for pages that are about one consumer. */
    String requiredConsumer() {
        return Objects.requireNonNull(consumer);
    }

    boolean includes(DeliveryRow delivery) {
        return consumer == null || consumer.equals(delivery.consumerKey());
    }

    /** The page with the endpoints of a consumer. */
    public String home(String consumerKey) {
        return portal() ? "/portal" : "/app/consumers/" + consumerKey;
    }

    public String newEndpoint(String consumerKey) {
        return home(consumerKey) + "/endpoints/new";
    }

    public String endpoint(String consumerKey, UUID id) {
        return home(consumerKey) + "/endpoints/" + id;
    }

    public String template(String consumerKey, UUID id) {
        return endpoint(consumerKey, id) + "/template";
    }

    public String conditions(String consumerKey, UUID id) {
        return endpoint(consumerKey, id) + "/conditions";
    }

    public String headers(String consumerKey, UUID id) {
        return endpoint(consumerKey, id) + "/headers";
    }

    /** Only in the dashboard. */
    public String source(String consumerKey, UUID id) {
        return home(consumerKey) + "/sources/" + id;
    }

    public String deliveries() {
        return portal() ? "/portal/deliveries" : "/app/deliveries";
    }

    public String delivery(UUID id) {
        return deliveries() + "/" + id;
    }
}
