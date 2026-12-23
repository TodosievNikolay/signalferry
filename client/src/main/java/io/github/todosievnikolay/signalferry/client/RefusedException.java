package io.github.todosievnikolay.signalferry.client;

import java.util.Map;

/** SignalFerry understood the request and said no. The same request will fail again, so something has to be changed. */
public final class RefusedException extends SignalFerryException {

    private final int status;
    private final Map<String, String> errors;

    RefusedException(String message, int status, Map<String, String> errors) {
        super(message, null);
        this.status = status;
        this.errors = Map.copyOf(errors);
    }

    /** The HTTP status, for example 401 for a wrong API key or 404 for an unknown consumer. */
    public int status() {
        return status;
    }

    /** What is wrong with single fields of the request; empty if the problem is a different one. */
    public Map<String, String> errors() {
        return errors;
    }
}
