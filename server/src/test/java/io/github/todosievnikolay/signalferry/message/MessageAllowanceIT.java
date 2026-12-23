package io.github.todosievnikolay.signalferry.message;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.support.ServerTest;
import io.github.todosievnikolay.signalferry.tenant.TenantLimits;
import io.github.todosievnikolay.signalferry.tenant.TenantService;
import io.github.todosievnikolay.signalferry.web.TooManyRequestsException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/** Every object plays one node. */
@ServerTest
@TestPropertySource(properties = "signalferry.dispatcher.enabled=false")
class MessageAllowanceIT {

    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private TenantService tenants;

    @Test
    void severalNodesShareOneLimit() throws Exception {
        UUID tenant = tenants.create("Acme");
        long start = System.nanoTime();
        List<MessageAllowance> nodes = List.of(node(), node(), node());

        int allowed = 0;
        try (ExecutorService clients = Executors.newCachedThreadPool()) {
            List<Callable<Integer>> calls = IntStream.range(0, 12).<Callable<Integer>>mapToObj(
                    i -> () -> takeUntilRefused(nodes.get(i % nodes.size()), tenant, 50)).toList();
            for (Future<Integer> call : clients.invokeAll(calls)) {
                allowed += call.get();
            }
        }

        // the burst of ten seconds, plus what has grown again since the start
        double seconds = (System.nanoTime() - start) / 1e9;
        assertThat(allowed).isBetween(500, 500 + (int) Math.ceil(50 * seconds));
    }

    @Test
    void theAllowanceGrowsAgainAtTheRateOfTheLimit() throws Exception {
        UUID tenant = tenants.create("Acme");
        MessageAllowance node = node();
        takeUntilRefused(node, tenant, 100);

        long start = System.nanoTime();
        Thread.sleep(Duration.ofMillis(600));
        int allowed = takeUntilRefused(node, tenant, 100);

        double seconds = (System.nanoTime() - start) / 1e9;
        assertThat(allowed).isBetween(50, (int) Math.ceil(100 * (seconds + 0.1)));
    }

    @Test
    void aSmallLimitWorksToo() {
        UUID tenant = tenants.create("Acme");

        assertThat(takeUntilRefused(node(), tenant, 1)).isBetween(10, 11);
    }

    @Test
    void tenantsDoNotUseUpTheAllowanceOfOthers() {
        MessageAllowance node = node();
        takeUntilRefused(node, tenants.create("Loud"), 1);

        assertThat(takeUntilRefused(node, tenants.create("Quiet"), 1)).isBetween(10, 11);
    }

    private MessageAllowance node() {
        return new MessageAllowance(jdbc, new SimpleMeterRegistry());
    }

    private static int takeUntilRefused(MessageAllowance node, UUID tenant, int perSecond) {
        TenantLimits limits = new TenantLimits(perSecond, 1, 1, 1, null, false, null);
        for (int taken = 0; ; taken++) {
            try {
                node.take(tenant, limits);
            } catch (TooManyRequestsException e) {
                return taken;
            }
        }
    }
}
