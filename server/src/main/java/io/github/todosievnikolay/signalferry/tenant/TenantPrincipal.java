package io.github.todosievnikolay.signalferry.tenant;

import java.util.UUID;

/**
 * Who is calling. Every query of the API is limited to this tenant.
 *
 * @param limits read together with the key, because sending a message needs them every time
 */
public record TenantPrincipal(UUID tenantId, UUID apiKeyId, TenantLimits limits) {
}
