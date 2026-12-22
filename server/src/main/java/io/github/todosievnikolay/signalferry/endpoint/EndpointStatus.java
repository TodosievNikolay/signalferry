package io.github.todosievnikolay.signalferry.endpoint;

public enum EndpointStatus {
    ACTIVE,
    /** Switched off by the tenant: new messages wait in the queue. */
    PAUSED,
    /** Switched off by SignalFerry because the receiver is gone: new messages are not queued for it. */
    DISABLED
}
