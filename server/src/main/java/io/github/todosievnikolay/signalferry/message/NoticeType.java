package io.github.todosievnikolay.signalferry.message;

import java.util.Arrays;
import java.util.List;

/**
 * What SignalFerry itself tells a tenant, as messages of its consumer for notices. Every notice has a text for people in
 * {@code text} and a page of the dashboard in {@code link}; the other fields are for programs. One notice can be about many
 * endpoints, see EndpointNotices.
 */
public enum NoticeType {

    ENDPOINT_FAILING("signalferry.endpoint.failing",
            "Endpoints have been failing for a day. SignalFerry goes on trying, but later it switches them off.", """
            {
              "text": "2 endpoints at example.com keep failing. If nothing changes, the first of them is switched off after 4 February, 09:28 UTC.\\n- Harbour Coffee (shop-42)\\n- Kettle & Co (shop-23)",
              "link": "https://signalferry.example.com/app/problems",
              "endpoints": [
                {
                  "consumer": "shop-42",
                  "endpointId": "019c12f7-3a5e-7000-8000-4d1f0a6b2c3d",
                  "url": "https://example.com/hooks/42",
                  "failingSince": "2026-01-30T09:28:40Z",
                  "disabledAfter": "2026-02-04T09:28:40Z"
                },
                {
                  "consumer": "shop-23",
                  "endpointId": "019c12f7-41b2-7000-8000-9a7c5e3d1f08",
                  "url": "https://example.com/hooks/23",
                  "failingSince": "2026-01-30T09:31:05Z",
                  "disabledAfter": "2026-02-04T09:31:05Z"
                }
              ]
            }"""),
    ENDPOINT_DISABLED("signalferry.endpoint.disabled",
            "SignalFerry has switched endpoints off. New events are not kept for them until somebody activates them again.", """
            {
              "text": "The endpoint of Harbour Coffee (shop-42) at example.com was switched off because the receiver answered 410 Gone. New events are not kept for it until somebody activates it again.",
              "link": "https://signalferry.example.com/app/consumers/shop-42/endpoints/019c12f7-3a5e-7000-8000-4d1f0a6b2c3d",
              "endpoints": [
                {
                  "consumer": "shop-42",
                  "endpointId": "019c12f7-3a5e-7000-8000-4d1f0a6b2c3d",
                  "url": "https://example.com/hooks/42",
                  "reason": "the receiver answered 410 Gone"
                }
              ]
            }"""),
    ENDPOINT_RECOVERED("signalferry.endpoint.recovered",
            "Endpoints work again, after one of the two notices above.", """
            {
              "text": "The endpoint of Harbour Coffee (shop-42) at example.com works again.",
              "link": "https://signalferry.example.com/app/consumers/shop-42/endpoints/019c12f7-3a5e-7000-8000-4d1f0a6b2c3d",
              "endpoints": [
                {
                  "consumer": "shop-42",
                  "endpointId": "019c12f7-3a5e-7000-8000-4d1f0a6b2c3d",
                  "url": "https://example.com/hooks/42"
                }
              ]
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
