package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.endpoint.Endpoint;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** One line in a table of endpoints. */
public record EndpointRow(Endpoint endpoint, EndpointState state, DashboardQueries.Counts counts) {

    static List<EndpointRow> of(List<Endpoint> endpoints, DashboardQueries queries) {
        Map<UUID, DashboardQueries.Counts> counts = queries.counts(endpoints.stream().map(Endpoint::id).toList());
        return endpoints.stream().map(endpoint -> new EndpointRow(endpoint, EndpointPages.state(endpoint),
                counts.getOrDefault(endpoint.id(), DashboardQueries.Counts.NONE))).toList();
    }
}
