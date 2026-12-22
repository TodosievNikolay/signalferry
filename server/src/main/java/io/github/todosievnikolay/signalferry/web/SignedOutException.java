package io.github.todosievnikolay.signalferry.web;

/** The session is not valid any more; people have to sign in again. */
public class SignedOutException extends RuntimeException {

    public SignedOutException() {
        super("signed out");
    }
}
