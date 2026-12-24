package io.github.todosievnikolay.signalferry.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.endpoint.EndpointStatus;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

class UiTest {

    /** The same setting as in application.yml. */
    private final Ui ui = new Ui(
            JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build());

    @Test
    void numbersAreReadable() {
        assertThat(ui.count(1234567)).isEqualTo("1,234,567");
        assertThat(ui.plural(1, "failure", "failures")).isEqualTo("1 failure");
        assertThat(ui.plural(2000, "failure", "failures")).isEqualTo("2,000 failures");
        assertThat(ui.duration(999)).isEqualTo("999 ms");
        assertThat(ui.duration(1500)).isEqualTo("1.5 s");
        assertThat(ui.duration(60_000)).isEqualTo("1 min");
        assertThat(ui.duration(312_400)).isEqualTo("5 min 12 s");
        assertThat(ui.utc(Instant.parse("2026-12-22T20:01:07.5Z"))).isEqualTo("22 Dec, 20:01:07 UTC");
    }

    @Test
    void hundredPercentMeansAllOfThem() {
        assertThat(ui.percent(100_000, 100_000)).isEqualTo("100%");
        assertThat(ui.percent(99_999, 100_000)).isEqualTo("99.9%");
        assertThat(ui.percent(0, 0)).isEqualTo("0%");
    }

    @Test
    void prettyJsonKeepsNumbersAndOtherText() {
        assertThat(ui.pretty("{\"a\":49.90,\"big\":12345678901234567890}").replace("\r", ""))
                .isEqualTo("{\n  \"a\": 49.90,\n  \"big\": 12345678901234567890\n}");
        assertThat(ui.pretty("no json")).isEqualTo("no json");
    }

    @Test
    void theStateOfAnEndpointIncludesItsHealth() {
        Instant later = Instant.now().plusSeconds(60);
        assertThat(EndpointState.of(EndpointStatus.ACTIVE, 0, null)).isEqualTo(EndpointState.WORKING);
        assertThat(EndpointState.of(EndpointStatus.ACTIVE, 2, null)).isEqualTo(EndpointState.FAILING);
        assertThat(EndpointState.of(EndpointStatus.ACTIVE, 5, later)).isEqualTo(EndpointState.RESTING);
        assertThat(EndpointState.of(EndpointStatus.ACTIVE, 5, Instant.now().minusSeconds(1))).isEqualTo(EndpointState.FAILING);
        assertThat(EndpointState.of(EndpointStatus.PAUSED, 5, later)).isEqualTo(EndpointState.PAUSED);
    }
}
