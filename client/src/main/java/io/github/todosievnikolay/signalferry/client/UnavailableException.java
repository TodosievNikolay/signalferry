package io.github.todosievnikolay.signalferry.client;

/**
 * There was no usable answer, although the call was repeated where that is safe. The server may have done the work all
 * the same. A message can be sent again later: with the same idempotency key it is not delivered twice.
 */
public final class UnavailableException extends SignalFerryException {

    UnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
