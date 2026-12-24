package io.github.todosievnikolay.signalferry.dashboard;

import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** The part of the queries of the dashboard that other pages use too. */
@Component
public class LatestDeliveries {

    private final DashboardQueries queries;

    LatestDeliveries(DashboardQueries queries) {
        this.queries = queries;
    }

    /** The newest first. */
    public List<DeliveryRow> of(UUID tenantId, UUID endpointId, int limit) {
        return queries.deliveries(tenantId, new DashboardQueries.DeliveryFilter(null, endpointId, null), null, limit).data();
    }
}
