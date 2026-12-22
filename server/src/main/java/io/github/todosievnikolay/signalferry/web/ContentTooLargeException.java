package io.github.todosievnikolay.signalferry.web;

public class ContentTooLargeException extends RuntimeException {

    public ContentTooLargeException(String message) {
        super(message);
    }
}
