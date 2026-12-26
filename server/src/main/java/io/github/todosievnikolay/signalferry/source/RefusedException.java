package io.github.todosievnikolay.signalferry.source;

import org.springframework.http.HttpStatus;

/** What a sender gets instead of a success. Many of them show the answer to a person. */
class RefusedException extends RuntimeException {

    private final HttpStatus status;

    RefusedException(HttpStatus status, String reason) {
        super(reason);
        this.status = status;
    }

    HttpStatus status() {
        return status;
    }
}
