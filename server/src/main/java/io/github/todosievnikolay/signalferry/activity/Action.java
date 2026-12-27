package io.github.todosievnikolay.signalferry.activity;

/**
 * What can be found in the log: changes to settings and to who may do what, and decisions about events that did not
 * arrive. Sending and reading are not in it. The names are part of the API and of the database, so they stay.
 */
public enum Action {
    CONSUMER_CREATED("Created a consumer"),
    CONSUMER_RENAMED("Renamed a consumer"),
    CONSUMER_DELETED("Deleted a consumer"),

    ENDPOINT_CREATED("Added an endpoint"),
    ENDPOINT_CHANGED("Changed an endpoint"),
    ENDPOINT_PAUSED("Paused an endpoint"),
    ENDPOINT_ACTIVATED("Activated an endpoint"),
    ENDPOINT_SWITCHED_OFF("Switched off an endpoint"),
    ENDPOINT_DELETED("Deleted an endpoint"),
    SECRET_REPLACED("Replaced a signing secret"),
    DELIVERIES_REPLAYED("Sent failed deliveries again"),
    DELIVERY_SKIPPED("Gave up a delivery"),

    SOURCE_CREATED("Added a source"),
    SOURCE_SECRET_SET("Set the secret of a source"),
    SOURCE_DELETED("Deleted a source"),

    EVENT_TYPE_ADDED("Added an event to the list"),
    EVENT_TYPE_CHANGED("Changed an event in the list"),
    EVENT_TYPE_REMOVED("Removed an event from the list"),

    NOTICES_ON("Turned notices on"),
    NOTICES_OFF("Turned notices off"),

    PORTAL_LINK_CREATED("Created a link into the portal"),
    PORTAL_ACCESS_ENDED("Ended all access to the portal"),

    KEY_CREATED("Created an API key"),
    KEY_REVOKED("Revoked an API key"),

    MEMBER_INVITED("Invited somebody"),
    INVITATION_WITHDRAWN("Withdrew an invitation"),
    MEMBER_JOINED("Joined the team"),
    ROLE_CHANGED("Changed a role"),
    MEMBER_REMOVED("Removed somebody from the team"),
    SECOND_FACTOR_REQUIRED("Required a second factor from everybody"),
    SECOND_FACTOR_OPTIONAL("Stopped requiring a second factor"),

    PASSWORD_CHANGED("Set a new password"),
    PASSWORD_LINK_CREATED("Created a link for a new password"),
    SECOND_FACTOR_ON("Turned on a second factor"),
    SECOND_FACTOR_OFF("Turned off a second factor"),
    RECOVERY_CODES_REPLACED("Replaced the recovery codes"),

    LIMITS_CHANGED("Changed the limits"),
    PLAN_CHANGED("Changed the plan");

    private final String label;

    Action(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
