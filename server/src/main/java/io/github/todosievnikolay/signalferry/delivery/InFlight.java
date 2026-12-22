package io.github.todosievnikolay.signalferry.delivery;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Counts the requests this node is making, in total and per endpoint. */
class InFlight {

    private final Map<UUID, Integer> perEndpoint = new HashMap<>();
    private int total;

    synchronized void started(UUID endpointId) {
        perEndpoint.merge(endpointId, 1, Integer::sum);
        total++;
    }

    synchronized void finished(UUID endpointId) {
        // returning null removes the entry, so the map does not grow with every endpoint ever seen
        perEndpoint.computeIfPresent(endpointId, (id, count) -> count == 1 ? null : count - 1);
        total--;
    }

    synchronized int total() {
        return total;
    }

    synchronized Map<UUID, Integer> perEndpoint() {
        return Map.copyOf(perEndpoint);
    }
}
