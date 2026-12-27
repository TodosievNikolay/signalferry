package io.github.todosievnikolay.signalferry;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.SmartLifecycle;

/**
 * Stops the server when the process is asked to end: first the dispatcher, which finishes the deliveries that are on their
 * way, then the web server, which finishes its requests. Then the process ends at once. Spring would look through all its
 * objects before that and take everything apart after it, and nobody needs that: all that must survive is in the database,
 * and the end of the process closes the connections.
 *
 * <p>On a server with little memory most of the process is on the disk after a quiet time. There, all that work of Spring
 * means reading everything from the disk first. It took more than 10 seconds, and during an update requests wait meanwhile.
 */
class QuickExit implements ApplicationListener<ApplicationReadyEvent> {

    private static final Logger log = LoggerFactory.getLogger(QuickExit.class);
    /** The same as without this class: 128 + the number of SIGTERM, with which Docker and systemd stop a process. */
    private static final int STOPPED_BY_SIGNAL = 143;
    /** Together with the 20 s of the dispatcher less than the 40 s after which Docker ends the process, see docker-compose.yml. */
    private static final long TIMEOUT_SECONDS = 15;

    static void addTo(SpringApplication application) {
        application.setRegisterShutdownHook(false);
        application.addListeners(new QuickExit());
    }

    /** Only now: a start that fails ends as usual, with its explanation in the log. */
    @Override
    public void onApplicationEvent(ApplicationReadyEvent event) {
        List<SmartLifecycle> inOrder = event.getApplicationContext().getBeansOfType(SmartLifecycle.class).values().stream()
                .filter(part -> part.getPhase() >= WebServerApplicationContext.GRACEFUL_SHUTDOWN_PHASE)
                .sorted(Comparator.comparingInt(SmartLifecycle::getPhase).reversed())
                .toList();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> stop(inOrder), "quick-exit"));
    }

    private static void stop(List<SmartLifecycle> inOrder) {
        try {
            log.info("Stopping");
            for (SmartLifecycle part : inOrder) {
                if (!part.isRunning()) {
                    continue;
                }
                CountDownLatch stopped = new CountDownLatch(1);
                part.stop(stopped::countDown);
                if (!stopped.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                    log.warn("{} has not stopped in {} s", part, TIMEOUT_SECONDS);
                }
            }
            log.info("Stopped");
        } catch (InterruptedException | RuntimeException e) {
            log.error("Could not stop in the right order", e);
        } finally {
            Runtime.getRuntime().halt(STOPPED_BY_SIGNAL);
        }
    }
}
