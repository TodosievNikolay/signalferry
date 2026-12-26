package io.github.todosievnikolay.signalferry.web;

import java.io.IOException;

/** Comes while somebody reads the body, because only then it is known how large it is. */
public class RequestTooLargeException extends IOException {

    RequestTooLargeException(long limit) {
        super("the request body is larger than " + limit + " bytes");
    }
}
