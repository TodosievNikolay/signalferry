package io.github.todosievnikolay.signalferry.dashboard;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ColumnChartTest {

    private static DashboardQueries.Slot slot(long delivered, long open, long failed) {
        return new DashboardQueries.Slot(Instant.EPOCH, Instant.EPOCH.plusSeconds(3600), delivered, open, failed);
    }

    private static List<ColumnChart.Segment> segments(DashboardQueries.Slot slot) {
        return ColumnChart.of(List.of(slot)).columns().getFirst().segments();
    }

    @ParameterizedTest
    @CsvSource({"0, 2", "1, 2", "3, 4", "7, 8", "13, 16", "17, 20", "100, 100", "101, 120", "1700, 2000"})
    void theScaleEndsAtAnEvenRoundNumber(long value, long maximum) {
        assertThat(ColumnChart.niceMaximum(value)).isEqualTo(maximum);
    }

    @Test
    void anEmptyPeriodHasColumnsWithoutSegments() {
        ColumnChart chart = ColumnChart.of(Collections.nCopies(24, slot(0, 0, 0)));

        assertThat(chart.columns()).hasSize(24).allSatisfy(column -> assertThat(column.segments()).isEmpty());
        assertThat(chart.columns().getLast().labelled()).isTrue();
        assertThat(chart.columns().stream().filter(ColumnChart.Column::labelled)).hasSize(6);
    }

    @Test
    void oneFailureAmongThousandsStaysVisible() {
        List<ColumnChart.Segment> segments = segments(slot(10_000, 0, 1));

        assertThat(segments).extracting(ColumnChart.Segment::flag).containsExactly(Flag.GOOD, Flag.BAD);
        assertThat(segments.getLast().height()).isGreaterThanOrEqualTo(3);
        assertThat(segments.getLast().top()).isTrue();
        assertThat(segments.getFirst().top()).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"10000, 1, 1", "1, 1, 1", "5000, 5000, 0", "0, 0, 1", "1, 10000, 1", "33, 33, 34"})
    void segmentsStandOnTheBaseLineAndNeverOverlapOrLeaveThePlot(long delivered, long open, long failed) {
        List<ColumnChart.Segment> segments = segments(slot(delivered, open, failed));

        assertThat(segments.getFirst().y() + segments.getFirst().height()).isEqualTo(ColumnChart.HEIGHT);
        assertThat(segments.getLast().y()).isNotNegative();
        for (int i = 1; i < segments.size(); i++) {
            assertThat(segments.get(i).y() + segments.get(i).height()).isEqualTo(segments.get(i - 1).y() - 2);
        }
    }
}
