package io.github.todosievnikolay.signalferry.client;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A URL to which a consumer gets webhooks.
 *
 * @param eventTypes   empty means every event; {@code invoice.*} means every event that starts with {@code invoice.}
 * @param template     JSON text that says what the body looks like, see {@link Changes#template}; null if events are sent
 *                     as they are
 * @param statusReason why SignalFerry has disabled the endpoint, otherwise null
 */
public record Endpoint(UUID id, String url, String description, List<String> eventTypes, String template,
        Status status, String statusReason, Health health, Instant createdAt, Instant updatedAt) {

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

        private Changes(Json.Writer fields) {
            this.fields = fields;
        }

        public Changes url(String url) {
            return new Changes(fields.with("url", url));
        }

        public Changes description(String description) {
            return new Changes(fields.with("description", description));
        }

        /** Replaces the whole list; an empty one means every event. */
        public Changes eventTypes(List<String> eventTypes) {
            return new Changes(fields.with("eventTypes", eventTypes));
        }

        /**
         * For a receiver that expects something else than the usual event. A template is the JSON that it gets, with
         * placeholders in its texts: {@code {"text": "Order {{ data.id }} is paid"}}.
         *
         * @throws IllegalArgumentException if it is not JSON
         */
        public Changes template(String template) {
            return new Changes(fields.raw("template", Json.check(template, "the template")));
        }

        /** Sends events as they are again. */
        public Changes withoutTemplate() {
            return new Changes(fields.raw("template", "null"));
        }

        String json() {
            return fields.toString();
        }
    }

    /** For example {@code Endpoint.change().url("https://example.com/new")}. */
    public static Changes change() {
        return new Changes(Json.writer());
    }

    /** New messages wait until the endpoint is active again. */
    public static Changes pause() {
        return new Changes(Json.writer().with("status", "PAUSED"));
    }

    /** Also for an endpoint that SignalFerry has disabled. */
    public static Changes activate() {
        return new Changes(Json.writer().with("status", "ACTIVE"));
    }

    static Endpoint read(Json.Fields fields) {
        Json.Fields health = fields.object("health");
        return new Endpoint(fields.id("id"), fields.text("url"), fields.text("description"), fields.texts("eventTypes"),
                fields.json("template"), fields.oneOf("status", Status.class, Status.UNKNOWN), fields.text("statusReason"),
                new Health(health.number("consecutiveFailures"), health.time("failingSince"),
                        health.time("circuitOpenUntil")),
                fields.time("createdAt"), fields.time("updatedAt"));
    }
}
