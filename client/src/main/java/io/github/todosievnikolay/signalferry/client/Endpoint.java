package io.github.todosievnikolay.signalferry.client;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A URL to which a consumer gets webhooks.
 *
 * @param eventTypes   empty means every event; {@code invoice.*} means every event that starts with {@code invoice.}
 * @param conditions   what the content of an event has to look like; empty if it does not matter
 * @param template     JSON text that says what the body looks like, see {@link Changes#template}; null if events are sent
 *                     as they are
 * @param headerNames  the headers that every request to it carries in addition; nobody can read their values again
 * @param statusReason why SignalFerry has disabled the endpoint, otherwise null
 */
public record Endpoint(UUID id, String url, String description, List<String> eventTypes,
        List<Condition> conditions, String template, List<String> headerNames, Status status,
        String statusReason, Health health, Instant createdAt, Instant updatedAt) {

    public enum Status {
        ACTIVE,
        /** Switched off by you: new messages wait. */
        PAUSED,
        /** Switched off by SignalFerry because the receiver is gone: new messages are not kept for it. */
        DISABLED,
        /** The server is newer than this library and knows more. */
        UNKNOWN
    }

    /**
     * @param failingSince     null if the last request was successful
     * @param circuitOpenUntil until then nothing is sent, to give a failing receiver a break; null if there is none
     */
    public record Health(int consecutiveFailures, Instant failingSince, Instant circuitOpenUntil) {
    }

    /** @param secret shown only once; the receiver needs it to verify the signatures */
    public record Created(Endpoint endpoint, String secret) {

        /** Without the secret, so that it does not get into a log. */
        @Override
        public String toString() {
            return "Created[" + endpoint + "]";
        }
    }

    /** What to change. Everything that is not mentioned stays as it is. */
    public static final class Changes {

        private final Json.Writer fields;
        private final Json.Writer headers;

        private Changes(Json.Writer fields, Json.Writer headers) {
            this.fields = fields;
            this.headers = headers;
        }

        private Changes with(Json.Writer fields) {
            return new Changes(fields, headers);
        }

        /** Headers do not move to another URL: give their values again, or remove them. */
        public Changes url(String url) {
            return with(fields.with("url", url));
        }

        public Changes description(String description) {
            return with(fields.with("description", description));
        }

        /** Replaces the whole list; an empty one means every event. */
        public Changes eventTypes(List<String> eventTypes) {
            return with(fields.with("eventTypes", eventTypes));
        }

        /**
         * Chooses events by their content too: only those are sent for which every condition is true. This replaces the
         * whole list; an empty one means that the content does not matter.
         */
        public Changes conditions(List<Condition> conditions) {
            return with(fields.raw("conditions", "[" + String.join(",", conditions.stream().map(Condition::json).toList()) + "]"));
        }

        /**
         * For a receiver that expects something else than the usual event. A template is the JSON that it gets, with
         * placeholders in its texts: {@code {"text": "Order {{ data.id }} is paid"}}.
         *
         * @throws IllegalArgumentException if it is not JSON
         */
        public Changes template(String template) {
            return with(fields.raw("template", Json.check(template, "the template")));
        }

        /** Sends events as they are again. */
        public Changes withoutTemplate() {
            return with(fields.raw("template", "null"));
        }

        /**
         * Adds or replaces a header that every request carries, for example the key that the receiver wants to see:
         * {@code header("Authorization", "Bearer …")}. The others stay.
         */
        public Changes header(String name, String value) {
            return new Changes(fields, headers.with(name, value));
        }

        public Changes withoutHeader(String name) {
            return new Changes(fields, headers.raw(name, "null"));
        }

        String json() {
            return (headers.fields().isEmpty() ? fields : fields.raw("headers", headers.toString())).toString();
        }
    }

    /** For example {@code Endpoint.change().url("https://example.com/new")}. */
    public static Changes change() {
        return new Changes(Json.writer(), Json.writer());
    }

    /** For a new endpoint, for example {@code Endpoint.at("https://example.com").eventTypes(List.of("order.*"))}. */
    public static Changes at(String url) {
        return change().url(url);
    }

    /** New messages wait until the endpoint is active again. */
    public static Changes pause() {
        return change().with(Json.writer().with("status", "PAUSED"));
    }

    /** Also for an endpoint that SignalFerry has disabled. */
    public static Changes activate() {
        return change().with(Json.writer().with("status", "ACTIVE"));
    }

    static Endpoint read(Json.Fields fields) {
        Json.Fields health = fields.object("health");
        return new Endpoint(fields.id("id"), fields.text("url"), fields.text("description"), fields.texts("eventTypes"),
                fields.objects("conditions").stream().map(Condition::read).toList(), fields.json("template"),
                fields.texts("headerNames"), fields.oneOf("status", Status.class, Status.UNKNOWN), fields.text("statusReason"),
                new Health(health.number("consecutiveFailures"), health.time("failingSince"),
                        health.time("circuitOpenUntil")),
                fields.time("createdAt"), fields.time("updatedAt"));
    }
}
