package io.github.todosievnikolay.signalferry.portal;

import io.github.todosievnikolay.signalferry.account.Throttle;
import io.github.todosievnikolay.signalferry.web.TooManyRequestsException;
import org.springframework.stereotype.Component;

/** Keeps one customer from using up what all customers of a tenant share. */
@Component
public class PortalLimits {

    private final Throttle throttle;
    private final PortalProperties properties;

    PortalLimits(Throttle throttle, PortalProperties properties) {
        this.throttle = throttle;
        this.properties = properties;
    }

    public int endpoints() {
        return properties.endpoints();
    }

    /**
     * Counts everything that makes SignalFerry send something. Test events take from the messages per second of the
     * tenant, and the URL can belong to somebody who does not want these requests.
     */
    public void countSending(PortalUser user) {
        if (!throttle.allowPortalSending(user.consumerId())) {
            throw new TooManyRequestsException("that was a lot in a short time; wait 15 minutes and try again");
        }
    }
}
