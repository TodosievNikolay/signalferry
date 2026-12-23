package io.github.todosievnikolay.signalferry.account;

/** What a member of a team may do. Each role can do everything that the ones after it can. */
public enum Role {
    OWNER("Owner", "an owner", "can do everything, also change the team and the API keys"),
    EDITOR("Editor", "an editor", "can change consumers and endpoints and send events again"),
    VIEWER("Viewer", "a viewer", "can look at everything, but change nothing");

    private final String label;
    private final String person;
    private final String rights;

    Role(String label, String person, String rights) {
        this.label = label;
        this.person = person;
        this.rights = rights;
    }

    public String label() {
        return label;
    }

    /** For a sentence: "You join as an editor." */
    public String person() {
        return person;
    }

    /** Goes on after "a viewer, who". */
    public String rights() {
        return rights;
    }

    public boolean includes(Role other) {
        return compareTo(other) <= 0;
    }

    public boolean canEdit() {
        return includes(EDITOR);
    }

    public boolean canManage() {
        return this == OWNER;
    }
}
