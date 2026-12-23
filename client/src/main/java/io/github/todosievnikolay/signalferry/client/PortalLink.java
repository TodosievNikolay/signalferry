package io.github.todosievnikolay.signalferry.client;

import java.time.Instant;

/**
 * The way for one of your customers into the portal, where it manages its endpoints itself.
 *
 * @param url       a secret: whoever has it can change the endpoints of the consumer, without a password
 * @param expiresAt when the link stops working; whoever is in the portal by then can stay longer
 */
public record PortalLink(String url, Instant expiresAt) {

    /** Without the URL, so that it does not get into a log. */
    @Override
    public String toString() {
        return "PortalLink[expiresAt=" + expiresAt + "]";
    }
}
