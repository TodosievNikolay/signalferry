package io.github.todosievnikolay.signalferry.web;

/** Also used when the object exists but belongs to another tenant, so ids of others cannot be probed. */
public class NotFoundException extends RuntimeException {

    public NotFoundException(String what) {
        super(what + " not found");
    }
}
