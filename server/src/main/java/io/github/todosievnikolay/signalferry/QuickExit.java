package io.github.todosievnikolay.signalferry;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.support.GenericApplicationContext;

/**
 * Ends the process as soon as the last delivery and the last request are finished. Spring would also take everything apart,
 * and nobody needs that: all that must survive is in the database, and the end of the process closes the connections.
 *
 * <p>On a server with little memory most of the process is on the disk after a quiet time. There, taking everything apart
 * means reading it from the disk first, which took more than 10 seconds, and during an update requests wait all that time.
 */
class QuickExit implements SmartLifecycle, ApplicationListener<ApplicationReadyEvent> {

    private static final Logger log = LoggerFactory.getLogger(QuickExit.class);
    /** The same as without this class: 128 + the number of SIGTERM, with which Docker and systemd stop a process. */
    private static final int STOPPED_BY_SIGNAL = 143;

    private volatile boolean ready;

    static void addTo(ConfigurableApplicationContext context) {
        ((GenericApplicationContext) context).registerBean("quickExit", QuickExit.class, QuickExit::new);
    }

    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        ready = true;
    }

    @Override
    public void start() {
        // nothing to start
    }

    @Override
    public void stop() {
        log.info("Stopped");
        Runtime.getRuntime().halt(STOPPED_BY_SIGNAL);
    }

    /** Spring stops only what is running. So a start that fails ends as usual, with its explanation in the log. */
    @Override
    public boolean isRunning() {
        return ready;
    }

    /** Later than the dispatcher and than the web server, which first waits for the requests that are being answered. */
    @Override
    public int getPhase() {
        return WebServerApplicationContext.GRACEFUL_SHUTDOWN_PHASE - 1;
    }
}
