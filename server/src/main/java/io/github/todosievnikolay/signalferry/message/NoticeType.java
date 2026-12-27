package io.github.todosievnikolay.signalferry.message;

import java.util.Arrays;
import java.util.List;

/**
 * What SignalFerry itself tells a tenant, as messages of its consumer for notices. Every notice has a sentence for people in
 * {@code text} and a page of the dashboard in {@code link}; the other fields are for programs.
 */
public enum NoticeType {

    ENDPOINT_FAILING("signalferry.endpoint.failing",
            "An endpoint has been failing for a day. SignalFerry goes on trying, but later it switches the endpoint off.", """
            {
              "text": "The endpoint of Harbour Coffee (shop-42) at example.com keeps failing. If nothing changes, it is switched off after 4 February, 09:28 UTC.",
              "link": "https://signalferry.example.com/app/consumers/shop-42/endpoints/019c12f7-3a5e-7000-8000-4d1f0a6b2c3d",
              "consumer": "shop-42",
              "endpointId": "019c12f7-3a5e-7000-8000-4d1f0a6b2c3d",
              "url": "https://example.com/hooks",
              "failingSince": "2026-01-30T09:28:40Z",
              "disabledAfter": "2026-02-04T09:28:40Z"
            }"""),
    ENDPOINT_DISABLED("signalferry.endpoint.disabled",
            "SignalFerry has switched an endpoint off. New events are not kept for it until somebody activates it again.", """
            {
              "text": "The endpoint of Harbour Coffee (shop-42) at example.com was switched off because the receiver answered 410 Gone. New events are not kept for it until somebody activates it again.",
              "link": "https://signalferry.example.com/app/consumers/shop-42/endpoints/019c12f7-3a5e-7000-8000-4d1f0a6b2c3d",
              "consumer": "shop-42",
              "endpointId": "019c12f7-3a5e-7000-8000-4d1f0a6b2c3d",
              "url": "https://example.com/hooks",
              "reason": "the receiver answered 410 Gone"
            }"""),
    ENDPOINT_RECOVERED("signalferry.endpoint.recovered",
            "An endpoint works again, after one of the two notices above.", """
            {
              "text": "The endpoint of Harbour Coffee (shop-42) at example.com works again.",
              "link": "https://signalferry.example.com/app/consumers/shop-42/endpoints/019c12f7-3a5e-7000-8000-4d1f0a6b2c3d",
              "consumer": "shop-42",
              "endpointId": "019c12f7-3a5e-7000-8000-4d1f0a6b2c3d",
              "url": "https://example.com/hooks"
            }"""),
    USAGE_HIGH("signalferry.usage.high", "80% of the messages of this month are used up.", """
            {
              "text": "80% of the 50,000 messages of January are used up. When all of them are, new ones are refused until 1 February (UTC).",
              "link": "https://signalferry.example.com/app/usage",
              "messages": 40000,
              "messagesPerMonth": 50000,
              "refused": false
            }"""),
    USAGE_USED_UP("signalferry.usage.used_up", "All messages of this month are used up.", """
            {
              "text": "All 50,000 messages of January are used up. New ones are refused until 1 February (UTC).",
              "link": "https://signalferry.example.com/app/usage",
              "messages": 50000,
              "messagesPerMonth": 50000,
              "refused": true
            }""");

    private static final List<EventType> LIST =
            Arrays.stream(values()).map(type -> new EventType(type.event, type.description, type.example)).toList();

    private final String event;
    private final String description;
    private final String example;

    NoticeType(String event, String description, String example) {
        this.event = event;
        this.description = description;
        this.example = example;
    }

    /** The name of the event. */
    public String event() {
        return event;
    }

    /** The same as the events that a tenant describes for its customers. */
    public static List<EventType> list() {
        return LIST;
    }

    public static boolean isNotice(String event) {
        return LIST.stream().anyMatch(type -> type.name().equals(event));
    }
}
