package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.delivery.Outcome;
import io.github.todosievnikolay.signalferry.message.Envelope;
import io.github.todosievnikolay.signalferry.message.EventType;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.PrettyPrinter;
import tools.jackson.core.util.DefaultPrettyPrinter;
import tools.jackson.core.util.Separators;
import tools.jackson.databind.json.JsonMapper;

/** Small formatting helpers for the templates, used as {@code @ui}. */
@Component("ui")
public class Ui {

    private static final DateTimeFormatter UTC =
            DateTimeFormatter.ofPattern("d MMM, HH:mm:ss 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH);

    private static final PrettyPrinter PRINTER = new DefaultPrettyPrinter(
            Separators.createDefaultInstance().withObjectNameValueSpacing(Separators.Spacing.AFTER));

    static final Instant EXAMPLE_TIME = Instant.parse("2026-01-31T09:30:15.250Z");
    static final UUID EXAMPLE_ID = Ids.lowestAt(EXAMPLE_TIME);

    private final JsonMapper json;

    Ui(JsonMapper json) {
        this.json = json;
    }

    /** Only until app.js replaces it with the local time of the reader. */
    public String utc(Instant time) {
        return UTC.format(time);
    }

    public String utcHour(Instant time) {
        return time.toString().substring(11, 16);
    }

    public String count(long number) {
        return String.format(Locale.ENGLISH, "%,d", number);
    }

    public String plural(long number, String one, String many) {
        return count(number) + " " + (number == 1 ? one : many);
    }

    /** Only whole kilobytes, because limits are set like that. */
    public String size(long bytes) {
        return bytes % 1024 == 0 ? count(bytes / 1024) + " KB" : plural(bytes, "byte", "bytes");
    }

    public String month(LocalDate day) {
        return MONTH.format(day);
    }

    public String day(LocalDate day) {
        return DAY.format(day);
    }

    public String duration(long millis) {
        if (millis >= 60_000) {
            return millis / 60_000 + " min" + (millis / 1000 % 60 == 0 ? "" : " " + millis / 1000 % 60 + " s");
        }
        return millis < 1000 ? millis + " ms" : String.format(Locale.ENGLISH, "%.1f s", millis / 1000.0);
    }

    /** Rounds down, so that 100 % means all of them. */
    public String percent(long part, long whole) {
        return whole == 0 ? "0%" : String.format(Locale.ENGLISH, "%.1f%%", Math.floor(1000.0 * part / whole) / 10)
                .replace(".0%", "%");
    }

    public String outcome(Outcome outcome) {
        return switch (outcome) {
            case DELIVERED -> "Delivered";
            case REJECTED -> "Rejected";
            case TIMEOUT -> "Timed out";
            case CONNECTION_FAILED -> "No connection";
            case ADDRESS_BLOCKED -> "Address not allowed";
            case TEMPLATE_FAILED -> "The template failed";
            case INTERNAL_ERROR -> "Error in SignalFerry";
        };
    }

    /** For reading only: the request contains the text as it was stored, because the signature covers every byte. */
    public String pretty(String text) {
        return pretty(json, text);
    }

    /** The whole body of a webhook with the example as its payload. */
    public String example(EventType type) {
        return pretty(exampleBody(type));
    }

    String exampleBody(EventType type) {
        return json.writeValueAsString(
                Envelope.of(json, type.name(), EXAMPLE_TIME, json.readTree(Objects.requireNonNull(type.example()))));
    }

    static String pretty(JsonMapper json, String text) {
        try {
            return json.writer().with(PRINTER).writeValueAsString(json.readTree(text));
        } catch (JacksonException e) {
            return text;
        }
    }
}
