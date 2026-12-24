package io.github.todosievnikolay.signalferry.web;

/** The person or the API key is known but may not do this. Objects of other tenants are "not found" instead. */
public class ForbiddenException extends RuntimeException {

    public ForbiddenException(String message) {
        super(message);
    }
}
