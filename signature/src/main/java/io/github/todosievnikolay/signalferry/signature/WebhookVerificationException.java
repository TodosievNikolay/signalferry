package io.github.todosievnikolay.signalferry.signature;

/** The webhook must not be trusted; answer with 400 or 401 and ignore the body. */
public class WebhookVerificationException extends RuntimeException {

    public WebhookVerificationException(String message) {
        super(message);
    }
}
