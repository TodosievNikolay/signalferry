package io.github.todosievnikolay.signalferry.support;

import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import java.time.Duration;
import java.util.List;
import org.springframework.util.unit.DataSize;

/** Settings for unit tests that need no Spring context. */
public final class TestProperties {

    public static final String MASTER_KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";

    private TestProperties() {
    }

    public static SignalFerryProperties create(boolean allowHttp, boolean allowPrivateNetworks, String masterKey,
            String... otherMasterKeys) {
        return new SignalFerryProperties("test-admin-token-0123456789", masterKey, List.of(otherMasterKeys),
                DataSize.ofKilobytes(256),
                new SignalFerryProperties.Targets(allowHttp, allowPrivateNetworks),
                new SignalFerryProperties.Http(Duration.ofMillis(500), Duration.ofMillis(700)),
                new SignalFerryProperties.Dispatcher(true, 16, 4, 8, 10, Duration.ofMillis(50), Duration.ofSeconds(2),
                        Duration.ofSeconds(1)),
                new SignalFerryProperties.Retry(List.of(Duration.ofSeconds(5), Duration.ofMinutes(5)), 0.2,
                        Duration.ofHours(1)),
                new SignalFerryProperties.Circuit(5, Duration.ofSeconds(30), Duration.ofMinutes(15), Duration.ofDays(5)),
                new SignalFerryProperties.Limits(100, 1000, DataSize.ofKilobytes(256), 30),
                List.of(), null,
                new SignalFerryProperties.CleanUp(Duration.ofMinutes(10), 500, 365),
                new SignalFerryProperties.Mail(null, 587, null, null, SignalFerryProperties.Mail.Security.STARTTLS, null,
                        Duration.ofSeconds(2)),
                new SignalFerryProperties.Warnings(Duration.ofMinutes(5), Duration.ofDays(1), Duration.ofHours(1)),
                new SignalFerryProperties.Notices(Duration.ofMinutes(1), Duration.ofMinutes(10)));
    }
}
