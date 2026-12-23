package io.github.todosievnikolay.signalferry.client;

/** A call did not succeed. The two subclasses need different reactions. */
public abstract sealed class SignalFerryException extends RuntimeException
        permits RefusedException, UnavailableException {

    SignalFerryException(String message, Throwable cause) {
        super(message, cause);
    }
}
