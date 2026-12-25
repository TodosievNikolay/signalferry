package io.github.todosievnikolay.signalferry.dashboard;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * What members can still open if their team requires a second factor and they have none: only what they need to set it up.
 * Everything without this annotation is closed for them. {@link PageFrame} checks it.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@interface OpenWithoutSecondFactor {
}
