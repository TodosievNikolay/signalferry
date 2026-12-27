package io.github.todosievnikolay.signalferry.condition;

import io.github.todosievnikolay.signalferry.web.InvalidRequestException;

/** A condition is wrong. The message is for the person who has written it. */
public class ConditionException extends InvalidRequestException {

    ConditionException(String message) {
        super(message);
    }
}
