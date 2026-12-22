package io.github.todosievnikolay.signalferry.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class RetryPolicyTest {

    private static final SignalFerryProperties.Retry SETTINGS = new SignalFerryProperties.Retry(
            List.of(Duration.ofSeconds(10), Duration.ofMinutes(1)), 0.2, Duration.ofHours(1));

    @Test
    void followsTheScheduleAndThenGivesUp() {
        RetryPolicy policy = new RetryPolicy(SETTINGS, () -> 0.5);

        assertThat(policy.nextDelay(1, null)).contains(Duration.ofSeconds(10));
        assertThat(policy.nextDelay(2, null)).contains(Duration.ofMinutes(1));
        assertThat(policy.nextDelay(3, null)).isEmpty();
        assertThat(policy.nextDelay(4, null)).isEmpty();
    }

    @Test
    void jitterMovesTheDelayByAtMostTwentyPercent() {
        assertThat(new RetryPolicy(SETTINGS, () -> 0).nextDelay(1, null)).contains(Duration.ofSeconds(8));
        assertThat(new RetryPolicy(SETTINGS, () -> 1).nextDelay(1, null)).contains(Duration.ofSeconds(12));
    }

    @Test
    void retryAfterCanOnlyMakeTheWaitLongerAndHasALimit() {
        RetryPolicy policy = new RetryPolicy(SETTINGS, () -> 0.5);

        assertThat(policy.nextDelay(1, Duration.ofSeconds(30))).contains(Duration.ofSeconds(30));
        assertThat(policy.nextDelay(1, Duration.ofSeconds(1))).contains(Duration.ofSeconds(10));
        assertThat(policy.nextDelay(1, Duration.ofSeconds(-5))).contains(Duration.ofSeconds(10));
        assertThat(policy.nextDelay(1, Duration.ofDays(30))).contains(Duration.ofHours(1));
        assertThat(policy.nextDelay(3, Duration.ofSeconds(30))).isEmpty();
    }
}
