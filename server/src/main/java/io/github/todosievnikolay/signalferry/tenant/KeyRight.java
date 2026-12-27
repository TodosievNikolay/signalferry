package io.github.todosievnikolay.signalferry.tenant;

/**
 * What an API key with limits may do. API keys themselves are missing here on purpose: a key that can create others could
 * give itself everything, so only a key without limits can do that.
 */
public enum KeyRight {

    /** All that an application does while it runs, so it needs no second key when it starts. */
    SEND("Send events", "All that most applications need. This includes creating consumers and describing events."),
    READ("Read", "Consumers, endpoints, sources, events with their contents, and whether they have arrived."),
    ACTIVITY("Read the activity log", "Who has changed what, with the email addresses of your team."),
    PORTAL("Open the portal", "Create the links with which your customers see and change their endpoints, for every customer."),
    MANAGE("Manage", "Add, change and delete endpoints and sources, send events again, delete consumers, turn notices on and off.");

    private final String label;
    private final String meaning;

    KeyRight(String label, String meaning) {
        this.label = label;
        this.meaning = meaning;
    }

    public String label() {
        return label;
    }

    public String meaning() {
        return meaning;
    }
}
