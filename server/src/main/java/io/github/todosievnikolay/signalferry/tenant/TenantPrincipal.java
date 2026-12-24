package io.github.todosievnikolay.signalferry.tenant;

import io.github.todosievnikolay.signalferry.activity.Acting;
import io.github.todosievnikolay.signalferry.activity.Actor;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Who is calling. Every query of the API is limited to this tenant.
 *
 * @param rights null: the key may do everything
 * @param limits read together with the key, because sending a message needs them every time
 */
public record TenantPrincipal(UUID tenantId, UUID apiKeyId, String keyName, @Nullable Set<KeyRight> rights,
        TenantLimits limits) implements Acting {

    @Override
    public Actor actor() {
        return new Actor(Actor.Kind.API_KEY, apiKeyId, keyName);
    }

    /** @param needed null: only a key without limits is enough */
    boolean may(@Nullable NeedsRight needed) {
        return rights == null || needed != null
                && (needed.value().length == 0 || Arrays.stream(needed.value()).anyMatch(rights::contains));
    }
}
