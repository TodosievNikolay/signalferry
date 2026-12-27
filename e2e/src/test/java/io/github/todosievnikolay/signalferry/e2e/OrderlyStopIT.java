package io.github.todosievnikolay.signalferry.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/**
 * A server that is asked to stop ends its process early instead of taking everything apart. What it has begun must be
 * finished before that, or every update would send webhooks twice.
 */
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "it cannot ask a process to stop, only end it")
class OrderlyStopIT {

    private static final int MESSAGES = 60;
    private static final int AT_THE_SAME_TIME = 10;

    @Test
    void whatIsOnItsWayIsFinishedAndTheRestIsLeftToTheNextServer() throws Exception {
        try (Cluster cluster = new Cluster(); CountingReceiver receiver = new CountingReceiver(Duration.ofSeconds(1))) {
            String limit = "--signalferry.dispatcher.max-in-flight-per-endpoint=" + AT_THE_SAME_TIME;
            Cluster.Node old = cluster.startNode(limit);
            String key = old.createTenant();
            old.json("PUT", "/v1/consumers/shop", key, "{\"name\":\"shop\"}");
            receiver.expect("shop", old.json("POST", "/v1/consumers/shop/endpoints", key,
                    "{\"url\":\"" + receiver.url("shop") + "\"}").get("secret").asString());
            for (int i = 0; i < MESSAGES; i++) {
                old.json("POST", "/v1/consumers/shop/messages", key, "{\"eventType\":\"order.created\",\"payload\":{\"n\":" + i + "}}");
            }
            while (receiver.arrivals().size() < AT_THE_SAME_TIME * 2) {
                Thread.sleep(20);
            }
            old.stop();

            assertThat(old.process().exitValue()).as("ended by SIGTERM").isEqualTo(128 + 15);
            assertThat(receiver.arrivals().size()).as("webhooks sent before the end").isLessThan(MESSAGES);
            assertThat(cluster.count("select count(*) from delivery where status = 'SUCCEEDED'")).as("all of them are saved")
                    .isEqualTo(receiver.arrivals().size());

            cluster.startNode(limit);
            long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
            while (cluster.count("select count(*) from delivery where status = 'PENDING'") > 0) {
                assertThat(System.nanoTime()).as("all deliveries finish in time").isLessThan(deadline);
                Thread.sleep(50);
            }
            assertThat(receiver.arrivals()).hasSize(MESSAGES);
            assertThat(receiver.arrivals().values()).as("nothing is sent twice").allMatch(times -> times.get() == 1);
        }
    }
}
