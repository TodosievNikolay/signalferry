package io.github.todosievnikolay.signalferry.delivery;

/** What happened to one attempt. */
public enum Outcome {
    /** The receiver answered 2xx. */
    DELIVERED,
    /** The receiver answered something else; redirects count too, because they are not followed. */
    REJECTED,
    TIMEOUT,
    CONNECTION_FAILED,
    /** The host resolves to an address we must not call, see AddressGuard. */
    ADDRESS_BLOCKED,
    /** The template of the endpoint makes no body out of this event. Nothing was sent, so it says nothing about the receiver. */
    TEMPLATE_FAILED,
    /** Our own fault, so it does not count against the endpoint. */
    INTERNAL_ERROR
}
