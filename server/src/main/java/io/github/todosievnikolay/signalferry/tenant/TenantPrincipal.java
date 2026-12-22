package io.github.todosievnikolay.signalferry.tenant;

import java.util.UUID;

/** Who is calling. Every query of the API is limited to this tenant. */
public record TenantPrincipal(UUID tenantId, UUID apiKeyId) {
}
