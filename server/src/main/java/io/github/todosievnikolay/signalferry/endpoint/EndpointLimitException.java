package io.github.todosievnikolay.signalferry.endpoint;

import io.github.todosievnikolay.signalferry.web.ConflictException;

public class EndpointLimitException extends ConflictException {

    private final boolean ofTenant;

    EndpointLimitException(int limit, boolean ofTenant) {
        super("the limit of " + limit + (limit == 1 ? " endpoint" : " endpoints") + " is reached");
        this.ofTenant = ofTenant;
    }

    /** Whether all consumers of the tenant together have too many endpoints, and not this one alone. */
    public boolean ofTenant() {
        return ofTenant;
    }
}
