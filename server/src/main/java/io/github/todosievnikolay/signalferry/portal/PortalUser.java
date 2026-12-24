package io.github.todosievnikolay.signalferry.portal;

import io.github.todosievnikolay.signalferry.activity.Acting;
import io.github.todosievnikolay.signalferry.activity.Actor;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Somebody who works for a customer of a tenant and came in through a link. It is not known who exactly: the tenant
 * has checked that before it gave out the link.
 *
 * @param consumerKey the only consumer whose data this person may see
 * @param name        of the consumer
 * @param company     the tenant, because this is the name that the customer knows
 */
public record PortalUser(UUID tenantId, UUID consumerId, String consumerKey, String name, String company,
        @Nullable String returnUrl) implements Acting {

    @Override
    public Actor actor() {
        return new Actor(Actor.Kind.CUSTOMER, consumerId, consumerKey);
    }
}
