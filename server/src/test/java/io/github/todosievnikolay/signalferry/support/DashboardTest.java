package io.github.todosievnikolay.signalferry.support;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.test.context.TestPropertySource;

/** Sign-up is on, and the dispatcher is off, so deliveries stay exactly as the test created them. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@ServerTest
@TestPropertySource(properties = {"signalferry.dashboard.signup=true", "signalferry.dispatcher.enabled=false"})
public @interface DashboardTest {
}
