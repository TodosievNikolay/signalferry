package io.github.todosievnikolay.signalferry.tenant;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Which right an API key needs for a call. A call without this annotation is only for keys without limits, so one that
 * somebody forgets to mark is closed and not open. {@link KeyRightCheck} looks at it.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface NeedsRight {

    /** One of them is enough. None at all: every key may do it. */
    KeyRight[] value();
}
