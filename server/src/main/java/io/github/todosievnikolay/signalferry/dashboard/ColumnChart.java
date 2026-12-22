package io.github.todosievnikolay.signalferry.dashboard;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.IntStream;

/**
 * The geometry of the column chart on the overview page. The server draws it as SVG, so it needs no chart library.
 * Horizontal values are percentages and vertical ones pixels: the chart fills any width and its text never stretches.
 */
public record ColumnChart(List<Tick> ticks, List<Column> columns, String slotWidth) {

    /** Height of the plot in pixels. */
    public static final int HEIGHT = 168;
    private static final int GAP = 2;
    /** One failure among thousands of deliveries is exactly what people look for, so it never disappears. */
    private static final int MIN_SEGMENT = 3;

    public record Tick(long value, int y) {
    }

    public record Segment(Flag flag, int y, int height, boolean top) {
    }

    /** @param x and width in percent */
    public record Column(DashboardQueries.Slot slot, String x, String hitX, String center, boolean labelled,
            List<Segment> segments) {
    }

    private static final double COLUMN_WIDTH = 2.1;

    public String columnWidth() {
        return percent(COLUMN_WIDTH);
    }

    public int height() {
        return HEIGHT;
    }

    static ColumnChart of(List<DashboardQueries.Slot> slots) {
        long max = niceMaximum(slots.stream().mapToLong(DashboardQueries.Slot::total).max().orElse(0));
        List<Tick> ticks = List.of(new Tick(max, 0), new Tick(max / 2, HEIGHT / 2), new Tick(0, HEIGHT));
        List<Column> columns = new ArrayList<>();
        double slot = 100.0 / slots.size();
        for (int i = 0; i < slots.size(); i++) {
            double center = slot * (i + 0.5);
            // a label every four hours or once a day, counted from the current slot
            boolean labelled = (slots.size() - 1 - i) % 4 == 0;
            columns.add(new Column(slots.get(i), percent(center - COLUMN_WIDTH / 2), percent(slot * i), percent(center), labelled,
                    segments(slots.get(i), max)));
        }
        return new ColumnChart(ticks, columns, percent(slot));
    }

    private static List<Segment> segments(DashboardQueries.Slot slot, long max) {
        record Part(Flag flag, long count) {
        }
        List<Part> parts = List.of(new Part(Flag.GOOD, slot.delivered()), new Part(Flag.WAITING, slot.open()),
                new Part(Flag.BAD, slot.failed())).stream().filter(part -> part.count() > 0).toList();
        int[] heights = parts.stream()
                .mapToInt(part -> Math.max(MIN_SEGMENT, (int) Math.round((double) part.count() / max * HEIGHT))).toArray();
        // tiny parts are drawn larger than they are; the largest part gives up the space, so the column fits
        int excess = IntStream.of(heights).sum() + GAP * (parts.size() - 1) - (int) Math.round((double) slot.total() / max * HEIGHT);
        int largest = IntStream.range(0, heights.length).reduce(0, (i, j) -> heights[j] > heights[i] ? j : i);
        if (parts.size() > 1) {
            heights[largest] = Math.max(MIN_SEGMENT, heights[largest] - excess);
        }
        List<Segment> segments = new ArrayList<>();
        int bottom = HEIGHT;
        for (int i = 0; i < heights.length; i++) {
            segments.add(new Segment(parts.get(i).flag(), bottom - heights[i], heights[i], i == heights.length - 1));
            bottom -= heights[i] + GAP;
        }
        return segments;
    }

    /** The next even "round" number: 2, 4, 6, 8, 10, 12, 16, 20, 40, ... so that the middle is a whole number. */
    static long niceMaximum(long value) {
        for (long magnitude = 1; ; magnitude *= 10) {
            for (long step : new long[] {2, 4, 6, 8, 10, 12, 16}) {
                if (step * magnitude >= value) {
                    return step * magnitude;
                }
            }
        }
    }

    private static String percent(double value) {
        return String.format(Locale.ROOT, "%.3f%%", value);
    }
}
