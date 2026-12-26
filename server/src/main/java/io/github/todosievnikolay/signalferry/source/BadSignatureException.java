package io.github.todosievnikolay.signalferry.source;

/** The request does not come from the sender, or the secret is not the right one. */
class BadSignatureException extends RuntimeException {

    BadSignatureException(String message) {
        super(message);
    }
}
