package io.github.todosievnikolay.signalferry.tenant;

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
public record TenantPrincipal(UUID tenantId, UUID apiKeyId, @Nullable Set<KeyRight> rights, TenantLimits limits) {

    /** @param needed null: only a key without limits is enough */
    boolean may(@Nullable NeedsRight needed) {
        return rights == null || needed != null
                && (needed.value().length == 0 || Arrays.stream(needed.value()).anyMatch(rights::contains));
    }
}
