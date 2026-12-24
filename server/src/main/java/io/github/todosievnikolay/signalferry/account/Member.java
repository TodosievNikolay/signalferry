package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.activity.Acting;
import io.github.todosievnikolay.signalferry.activity.Actor;
import java.io.Serializable;
import java.util.UUID;
import org.springframework.security.core.AuthenticatedPrincipal;

/** Who is signed in to the dashboard. It is stored in the session, so it contains nothing secret. */
public record Member(UUID id, UUID tenantId, String email) implements AuthenticatedPrincipal, Acting, Serializable {

    /** Sessions are found by this name, see {@link Sessions}. */
    @Override
    public String getName() {
        return id.toString();
    }

    @Override
    public Actor actor() {
        return new Actor(Actor.Kind.MEMBER, id, email);
    }
}
