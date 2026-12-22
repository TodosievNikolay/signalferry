package io.github.todosievnikolay.signalferry.dashboard;

/** The mark in front of a state. The same few colours mean the same thing on every page. */
public enum Flag {
    GOOD, RUNNING, WAITING, OFF, BAD;

    public String css() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
