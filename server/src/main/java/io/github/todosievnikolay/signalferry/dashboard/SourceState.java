package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.source.Source;

/** Whether events come in through a source, as people see it. */
public enum SourceState {

    NEEDS_SECRET("Secret missing", Flag.WAITING),
    SILENT("Nothing received yet", Flag.OFF),
    REFUSING("Last request refused", Flag.BAD),
    RECEIVING("Receiving", Flag.GOOD);

    private final String label;
    private final Flag flag;

    SourceState(String label, Flag flag) {
        this.label = label;
        this.flag = flag;
    }

    static SourceState of(Source source) {
        if (!source.hasSecret()) {
            return NEEDS_SECRET;
        }
        if (source.refusing()) {
            return REFUSING;
        }
        return source.lastReceivedAt() == null ? SILENT : RECEIVING;
    }

    public String label() {
        return label;
    }

    public Flag flag() {
        return flag;
    }
}
