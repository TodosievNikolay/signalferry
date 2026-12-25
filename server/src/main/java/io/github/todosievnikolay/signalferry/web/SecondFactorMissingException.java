package io.github.todosievnikolay.signalferry.web;

/** The team requires a second factor and this member has none; people have to set it up before they can go on. */
public class SecondFactorMissingException extends RuntimeException {

    public SecondFactorMissingException() {
        super("second factor missing");
    }
}
