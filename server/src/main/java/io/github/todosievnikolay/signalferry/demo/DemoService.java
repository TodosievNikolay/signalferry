package io.github.todosievnikolay.signalferry.demo;

import io.github.todosievnikolay.signalferry.account.DashboardProperties;
import io.github.todosievnikolay.signalferry.account.Throttle;
import io.github.todosievnikolay.signalferry.config.Hashing;
import io.github.todosievnikolay.signalferry.config.Tokens;
import io.github.todosievnikolay.signalferry.consumer.Consumer;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.dashboard.DeliveryRow;
import io.github.todosievnikolay.signalferry.dashboard.LatestDeliveries;
import io.github.todosievnikolay.signalferry.delivery.DeliveryService;
import io.github.todosievnikolay.signalferry.endpoint.EndpointService;
import io.github.todosievnikolay.signalferry.endpoint.SecretCipher;
import io.github.todosievnikolay.signalferry.message.MessageService;
import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.tenant.LimitService;
import io.github.todosievnikolay.signalferry.tenant.TenantService;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.TooManyRequestsException;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * What visitors of the start page do is no imitation. Each of them is a consumer of an ordinary tenant and has an
 * endpoint, and their events take the same way as all others: queue, signature, retries and log.
 */
@Service
class DemoService {

    /** Always the same, so that no setting has to name it. It has no members and no API keys. */
    static final UUID TENANT = UUID.fromString("00000000-0000-7000-8000-00000000de30");
    static final Duration KEPT = Duration.ofHours(1);
    private static final int SHOWN = 3;

    private final JdbcClient jdbc;
    private final DashboardProperties dashboard;
    private final TenantService tenants;
    private final LimitService limits;
    private final ConsumerService consumers;
    private final EndpointService endpoints;
    private final SecretCipher cipher;
    private final MessageService messages;
    private final DeliveryService deliveries;
    private final LatestDeliveries latest;
    private final Throttle throttle;
    private final JsonMapper json;
    private final TransactionTemplate transactions;

    DemoService(JdbcClient jdbc, DashboardProperties dashboard, TenantService tenants, LimitService limits,
            ConsumerService consumers, EndpointService endpoints, SecretCipher cipher, MessageService messages,
            DeliveryService deliveries, LatestDeliveries latest, Throttle throttle, JsonMapper json,
            TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.dashboard = dashboard;
        this.tenants = tenants;
        this.limits = limits;
        this.consumers = consumers;
        this.endpoints = endpoints;
        this.cipher = cipher;
        this.messages = messages;
        this.deliveries = deliveries;
        this.latest = latest;
        this.throttle = throttle;
        this.json = json;
        this.transactions = transactions;
    }

    private record Visit(UUID consumerId, String consumerKey, UUID endpointId, boolean receiverDown) {
    }

    /** @param token the cookie, or null if there is none */
    DemoView show(@Nullable String token) {
        Visit visit = find(token).orElse(null);
        if (visit == null) {
            return DemoView.of(false, List.of(), Instant.now());
        }
        List<DemoView.Event> events = latest.of(TENANT, visit.endpointId(), SHOWN).stream().map(this::event).toList();
        return DemoView.of(visit.receiverDown(), events, Instant.now());
    }

    private DemoView.Event event(DeliveryRow row) {
        return DemoView.Event.of(row, deliveries.get(TENANT, row.id()).attempts(),
                messages.get(TENANT, row.messageId()).body(), json);
    }

    /** @return the token to keep in the cookie; another one if the visit has ended meanwhile */
    String send(@Nullable String token, String address) {
        return act(token, address, visit -> {
            int order = ThreadLocalRandom.current().nextInt(1000, 10000);
            messages.accept(TENANT, limits.of(TENANT), visit.consumerKey(), "order.created",
                    json.createObjectNode().put("orderId", order).put("total", new BigDecimal("49.90")).put("currency", "EUR"),
                    null, null);
        });
    }

    String switchReceiver(@Nullable String token, String address, boolean down) {
        return act(token, address, visit -> jdbc.sql("update demo_visit set receiver_down = :down where consumer_id = :id")
                .param("down", down).param("id", visit.consumerId()).update());
    }

    void sendNow(@Nullable String token, String address, UUID deliveryId) {
        allow(address);
        Visit visit = find(token).orElseThrow(() -> new NotFoundException("visit"));
        if (latest.of(TENANT, visit.endpointId(), SHOWN).stream().noneMatch(row -> row.id().equals(deliveryId))) {
            throw new NotFoundException("delivery");
        }
        deliveries.retry(TENANT, deliveryId);
    }

    /** Only somebody who clicks gets a place in the database, not everybody who opens the page. */
    private String act(@Nullable String token, String address, java.util.function.Consumer<Visit> action) {
        allow(address);
        Visit known = find(token).orElse(null);
        String current = known == null ? Tokens.next() : token;
        action.accept(known == null ? begin(current) : known);
        return current;
    }

    private void allow(String address) {
        if (!throttle.allowDemo(address)) {
            throw new TooManyRequestsException("too many clicks in the demo");
        }
    }

    private Visit begin(String token) {
        return transactions.execute(status -> {
            createTenant();
            // the address of the receiver contains the id of the consumer, so the consumer has to be there first
            String key = "visitor-" + UUID.randomUUID();
            Consumer consumer = consumers.put(TENANT, key, "Visitor of the start page");
            UUID endpoint = endpoints.create(TENANT, key, dashboard.link(DemoReceiver.PATH + consumer.id()),
                    "", List.of()).endpoint().id();
            jdbc.sql("""
                            insert into demo_visit (consumer_id, endpoint_id, token_hash)
                            values (:consumerId, :endpointId, :hash)""")
                    .param("consumerId", consumer.id()).param("endpointId", endpoint)
                    .param("hash", Hashing.sha256(token)).update();
            return new Visit(consumer.id(), key, endpoint, false);
        });
    }

    private void createTenant() {
        if (tenants.createIfMissing(TENANT, "Demo on the start page")) {
            // as many endpoints as visitors can come in an hour, see Throttle
            limits.change(TENANT, new LimitService.Overrides(20, 4 * Throttle.DEMO_CLICKS + 100, null, 1, null));
        }
    }

    private Optional<Visit> find(@Nullable String token) {
        return token == null ? Optional.empty() : jdbc.sql("""
                        select v.consumer_id, c.key, v.endpoint_id, v.receiver_down
                        from demo_visit v join consumer c on c.id = v.consumer_id
                        where v.token_hash = :hash and v.created_at > now() - :keptMs * interval '1 millisecond'""")
                .param("hash", Hashing.sha256(token)).param("keptMs", KEPT.toMillis())
                .query((rs, row) -> new Visit(rs.getObject("consumer_id", UUID.class), rs.getString("key"),
                        rs.getObject("endpoint_id", UUID.class), rs.getBoolean("receiver_down")))
                .optional();
    }

    /** What the receiver of one visitor knows. A real one has its secret in its own settings. */
    record Receiver(boolean down, List<SigningSecret> secrets) {
    }

    Receiver receiver(UUID consumerId) {
        record Row(UUID endpointId, boolean down) {
        }
        Row row = jdbc.sql("select endpoint_id, receiver_down from demo_visit where consumer_id = :id")
                .param("id", consumerId)
                .query((rs, number) -> new Row(rs.getObject("endpoint_id", UUID.class), rs.getBoolean("receiver_down")))
                .optional().orElseThrow(() -> new NotFoundException("receiver"));
        return new Receiver(row.down(), jdbc.sql("select ciphertext from endpoint_secret where endpoint_id = :id")
                .param("id", row.endpointId()).query(byte[].class).list().stream()
                .map(secret -> cipher.decrypt(secret, row.endpointId())).toList());
    }

    /** Endpoints, events and attempts go with the consumer. */
    @Scheduled(fixedDelayString = "10m")
    void cleanUp() {
        jdbc.sql("""
                        delete from consumer where id in (
                            select consumer_id from demo_visit where created_at <= now() - :keptMs * interval '1 millisecond')""")
                .param("keptMs", KEPT.toMillis()).update();
        // nobody can look at the log of the demo, and every visitor adds two lines
        jdbc.sql("delete from activity where tenant_id = :tenant").param("tenant", TENANT).update();
    }
}
