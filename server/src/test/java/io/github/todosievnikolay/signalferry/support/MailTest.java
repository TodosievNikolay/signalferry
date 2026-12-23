package io.github.todosievnikolay.signalferry.support;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.ApplicationContextInitializer;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;

/** Like {@link DashboardTest}, but with a mail server. */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(initializers = {TestDatabase.class, MailTest.Settings.class})
@ActiveProfiles("test")
@TestPropertySource(properties = {"signalferry.dashboard.signup=true", "signalferry.dispatcher.enabled=false",
        "signalferry.mail.host=localhost", "signalferry.mail.security=none", "signalferry.mail.poll-interval=50ms",
        "signalferry.mail.from=SignalFerry <hooks@signalferry.test>"})
public @interface MailTest {

    MailServer SERVER = new MailServer(0);

    class Settings implements ApplicationContextInitializer<ConfigurableApplicationContext> {

        @Override
        public void initialize(ConfigurableApplicationContext context) {
            TestPropertyValues.of("signalferry.mail.port=" + SERVER.port()).applyTo(context);
        }
    }
}
