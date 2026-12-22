package io.github.todosievnikolay.signalferry.web;

import java.io.IOException;

class RequestTooLargeException extends IOException {

    RequestTooLargeException(long limit) {
        super("the request body is larger than " + limit + " bytes");
    }
}
