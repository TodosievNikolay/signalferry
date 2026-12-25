package io.github.todosievnikolay.signalferry.activity;

import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Who has done something.
 *
 * @param id   the id of the member, the API key or the consumer
 * @param name as it was at that moment: an email address, the name of the key or the key of the consumer
 */
public record Actor(Kind kind, @Nullable UUID id, String name) implements Acting {

    public enum Kind {
        MEMBER("", "the team"),
        API_KEY("API key", "API keys"),
        /** Somebody in the portal. Who exactly is only known to the company that gave out the link. */
        CUSTOMER("in the portal", "customers in the portal"),
        OPERATOR("of this server", "the operator"),
        SYSTEM("by itself", "SignalFerry itself");

        private final String note;
        private final String group;

        Kind(String note, String group) {
            this.note = note;
            this.group = group;
        }

        /** What a reader has to know besides the name. */
        public String note() {
            return note;
        }

        public String group() {
            return group;
        }
    }

    public static final Actor OPERATOR = new Actor(Kind.OPERATOR, null, "Operator");
    static final Actor SYSTEM = new Actor(Kind.SYSTEM, null, "SignalFerry");

    /** Whoever sent the request that runs now. Jobs and deliveries belong to no request. */
    public static Actor current() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof Acting principal
                ? principal.actor() : SYSTEM;
    }

    @Override
    public Actor actor() {
        return this;
    }
}
