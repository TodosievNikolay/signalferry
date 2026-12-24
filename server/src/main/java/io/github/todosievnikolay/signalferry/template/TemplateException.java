package io.github.todosievnikolay.signalferry.template;

import io.github.todosievnikolay.signalferry.web.InvalidRequestException;

/** The template is wrong, or cannot be used for this event. The message is for the person who has written it. */
public class TemplateException extends InvalidRequestException {

    TemplateException(String message) {
        super(message);
    }
}
