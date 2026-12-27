package io.github.todosievnikolay.signalferry.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.config.SignalFerryProperties.Plan;
import io.github.todosievnikolay.signalferry.support.TestProperties;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validation;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PlanSettingsTest {

    private final ApplicationContextRunner server = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withPropertyValues("signalferry.admin-token=test-admin-token-0123456789", "signalferry.master-key=" + TestProperties.MASTER_KEY)
            .withUserConfiguration(Settings.class);

    @EnableConfigurationProperties(SignalFerryProperties.class)
    static class Settings {
    }

    @Test
    void onlyAHostedInstallationHasPlans() {
        // docker-compose.yml passes on an empty value
        server.withPropertyValues("spring.profiles.active=", "signalferry.plans-contact=").run(context ->
                assertThat(context.getBean(SignalFerryProperties.class).plans()).isEmpty());
        server.withPropertyValues("spring.profiles.active=hosted", "signalferry.plans-contact=plans@example.com").run(context ->
                assertThat(context.getBean(SignalFerryProperties.class).plans()).extracting(Plan::id, Plan::price, Plan::softLimit)
                        .containsExactly(org.assertj.core.groups.Tuple.tuple("free", "€0", false),
                                org.assertj.core.groups.Tuple.tuple("pro", "€19 per month", true)));
    }

    @Test
    void plansWithoutAContactOrWithOneIdTwiceStopTheStart() {
        server.withPropertyValues("spring.profiles.active=hosted").run(context ->
                assertThat(context).hasFailed().getFailure().hasStackTraceContaining("plans-contact is required when there are plans"));

        Plan plan = new Plan("free", "Free", "€0", 1, false, TestProperties.create(false, false, TestProperties.MASTER_KEY).limits());
        SignalFerryProperties defaults = TestProperties.create(false, false, TestProperties.MASTER_KEY);
        SignalFerryProperties twice = new SignalFerryProperties(defaults.adminToken(), defaults.masterKey(), defaults.otherMasterKeys(),
                defaults.maxRequestSize(), defaults.targets(), defaults.http(), defaults.dispatcher(), defaults.retry(),
                defaults.circuit(), defaults.limits(), List.of(plan, plan), "plans@example.com", defaults.cleanUp(),
                defaults.mail(), defaults.warnings(), defaults.notices());
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            assertThat(factory.getValidator().validate(twice)).extracting(ConstraintViolation::getMessage)
                    .containsExactly("every plan needs an id of its own");
        }
    }
}
