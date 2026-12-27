package io.github.todosievnikolay.signalferry;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.activity.Action;
import io.github.todosievnikolay.signalferry.activity.Actor;
import io.github.todosievnikolay.signalferry.activity.Difference;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.condition.Condition;
import io.github.todosievnikolay.signalferry.condition.Operator;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.endpoint.Endpoint;
import io.github.todosievnikolay.signalferry.endpoint.EndpointService;
import io.github.todosievnikolay.signalferry.message.EventCatalogue;
import io.github.todosievnikolay.signalferry.message.MessageService;
import io.github.todosievnikolay.signalferry.source.Sender;
import io.github.todosievnikolay.signalferry.source.SourceService;
import io.github.todosievnikolay.signalferry.tenant.KeyRight;
import io.github.todosievnikolay.signalferry.tenant.LimitService;
import io.github.todosievnikolay.signalferry.tenant.TenantService;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** An invented company with a week of history, so that the dashboard of the development server is not empty. */
final class DemoData {

    static final String EMAIL = "demo@example.com";
    /** For the throwaway database of the development server only. */
    static final String PASSWORD = "demo-password-not-a-secret";

    private static final List<String> EVENTS =
            List.of("order.created", "order.created", "order.paid", "order.shipped", "order.cancelled", "invoice.paid");

    private final JdbcClient jdbc;
    private final Random random = new Random(7);

    private DemoData(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    static Member create(ApplicationContext context, int receiverPort) {
        DemoData data = new DemoData(context.getBean(JdbcClient.class));
        ConsumerService consumers = context.getBean(ConsumerService.class);
        EndpointService endpoints = context.getBean(EndpointService.class);
        String receiver = "http://localhost:" + receiverPort;

        Member member = context.getBean(AccountService.class).signUp("Fjord Commerce", EMAIL, PASSWORD);
        UUID tenant = member.tenantId();
        data.jdbc.sql("update member set email_confirmed_at = now() where id = :id").param("id", member.id()).update();
        // colleagues with fewer rights and the same password, to see the dashboard with their eyes
        data.jdbc.sql("""
                        insert into member (id, tenant_id, email, role, password_hash, email_confirmed_at)
                        select uuidv7(), tenant_id, colleague.email, colleague.role, password_hash, now()
                        from member, (values ('editor@example.com', 'EDITOR'), ('viewer@example.com', 'VIEWER')) colleague (email, role)
                        where member.id = :id""").param("id", member.id()).update();
        context.getBean(TenantService.class).createKey(tenant, "shop backend", Set.of(KeyRight.SEND, KeyRight.PORTAL));
        context.getBean(TenantService.class).createKey(tenant, "nightly report", Set.of(KeyRight.READ));
        context.getBean(TenantService.class).createKey(tenant, "setup script", null);
        data.jdbc.sql("""
                        update api_key set created_at = now() - interval '9 days',
                               last_used_at = case when name <> 'setup script' then now() - interval '4 minutes' end
                        where tenant_id = :id""").param("id", tenant).update();
        for (String[] shop : new String[][] {{"shop-17", "Lighthouse Books"}, {"shop-23", "Kettle & Co"},
                {"shop-31", "North Pier Bikes"}, {"shop-42", "Harbour Coffee"}}) {
            consumers.put(tenant, shop[0], shop[1]);
        }
        EventCatalogue events = context.getBean(EventCatalogue.class);
        JsonMapper json = context.getBean(JsonMapper.class);
        // order.cancelled is missing on purpose: the page for events notices it
        for (String[] event : new String[][] {
                {"order.created", "A customer has placed an order. It is not paid yet.",
                        "{\"orderId\":4711,\"total\":49.90,\"currency\":\"EUR\",\"items\":[{\"sku\":\"MUG-01\",\"quantity\":2}]}"},
                {"order.paid", "The money for an order has arrived.", "{\"orderId\":4711,\"total\":49.90,\"currency\":\"EUR\"}"},
                {"order.shipped", "A parcel is on its way.", "{\"orderId\":4711,\"carrier\":\"Fjord Post\",\"tracking\":\"FP-000-EXAMPLE\"}"},
                {"invoice.paid", "A monthly invoice has been paid.", "{\"invoiceId\":\"2026-01-17\",\"total\":19.00,\"currency\":\"EUR\"}"}}) {
            events.put(tenant, event[0], event[1], json.readTree(event[2]));
        }
        Endpoint books = endpoints.create(tenant, "shop-17", receiver + "/ok", "Warehouse", List.of()).endpoint();
        Endpoint kettle = endpoints.create(tenant, "shop-23", receiver + "/flaky", "Order sync", List.of("order.*")).endpoint();
        Endpoint bikes = endpoints.create(tenant, "shop-31", receiver + "/ok?target=billing", "Accounting", List.of("invoice.paid")).endpoint();
        Endpoint coffee = endpoints.create(tenant, "shop-42", receiver + "/fail", "Till in the old shop", List.of("order.*")).endpoint();
        endpoints.update(tenant, "shop-31", bikes.id(), EndpointService.Changes.toTemplate("""
                {
                  "text": "{{ data.total }} {{ data.currency }} for {{ data.invoiceId ?? data.orderId }}",
                  "booked_at": "{{ timestamp }}",
                  "key": "{{ id }}"
                }"""));
        endpoints.update(tenant, "shop-31", bikes.id(), EndpointService.Changes.toConditions(
                List.of(new Condition("data.currency", Operator.EQUALS, List.of("EUR", "PLN")))));
        endpoints.update(tenant, "shop-31", bikes.id(), EndpointService.Changes.toHeader("Authorization", "Bearer demo"));

        context.getBean(TransactionTemplate.class).executeWithoutResult(status -> {
            Instant now = Instant.now();
            for (int hour = 7 * 24; hour > 0; hour--) {
                // busy days and quiet nights
                double sun = Math.sin((now.minus(Duration.ofHours(hour)).atOffset(ZoneOffset.UTC).getHour() - 7) / 24.0 * 2 * Math.PI);
                int count = (int) Math.round(5 + 4 * sun + data.random.nextInt(3));
                for (int i = 0; i < count; i++) {
                    Instant at = now.minus(Duration.ofMinutes(hour * 60L - data.random.nextInt(55)));
                    Endpoint target = List.of(books, books, kettle, kettle, bikes).get(data.random.nextInt(5));
                    data.delivered(tenant, target, at, data.random.nextInt(12) == 0 ? 2 : 1);
                }
                // the till was down for a while four days ago, and nobody noticed for three days
                if (hour < 6 * 24 && hour > 5 * 24 - 10 && data.random.nextInt(3) > 0) {
                    data.failed(tenant, coffee, now.minus(Duration.ofMinutes(hour * 60L - 20)));
                }
            }
        });
        data.jdbc.sql("""
                        insert into message_count (tenant_id, month, slot, messages)
                        select :id, (date_trunc('month', now() at time zone 'UTC') - make_interval(months => ago))::date, 0, messages
                        from (values (0, 41307), (1, 38112), (2, 29854), (3, 12440)) used (ago, messages)""").param("id", tenant).update();
        MessageService messages = context.getBean(MessageService.class);
        for (Endpoint endpoint : List.of(books, kettle, coffee)) {
            String consumer = endpoint == books ? "shop-17" : endpoint == kettle ? "shop-23" : "shop-42";
            messages.sendTest(tenant, consumer, endpoint.id(), endpoint == kettle ? "order.paid" : null);
        }
        data.sources(tenant, context);
        // the till is still broken, so the later events of this order wait for the first one
        for (String event : List.of("order.created", "order.paid", "order.shipped")) {
            messages.accept(tenant, context.getBean(LimitService.class).of(tenant), "shop-42", event,
                    json.readTree("{\"orderId\":5120,\"total\":12.40,\"currency\":\"EUR\"}"), "order-5120", null);
        }
        data.history(member, kettle, bikes, coffee);
        return member;
    }

    /** One source works, one has a wrong secret, and one waits for its secret. */
    private void sources(UUID tenant, ApplicationContext context) {
        SourceService sources = context.getBean(SourceService.class);
        MessageService messages = context.getBean(MessageService.class);
        JsonMapper json = context.getBean(JsonMapper.class);
        for (String event : List.of("ping", "push", "pull_request.opened")) {
            messages.acceptReceived(tenant, context.getBean(LimitService.class).of(tenant), "shop-17", "github." + event,
                    json.readTree("{\"repository\":{\"full_name\":\"example/bookshop\"},\"sender\":{\"login\":\"octocat\"}}"), null);
        }
        UUID gitHub = sources.create(tenant, "shop-17", "github", Sender.GITHUB).source().id();
        UUID stripe = sources.create(tenant, "shop-17", "stripe", Sender.STRIPE).source().id();
        sources.setSecret(tenant, "shop-17", stripe, "whsec_invented_for_the_demo");
        sources.create(tenant, "shop-17", "shopify", Sender.SHOPIFY);
        jdbc.sql("update source set last_received_at = now() where id = :id").param("id", gitHub).update();
        jdbc.sql("""
                        update source set last_refused_at = now() - interval '7 minutes',
                               last_refusal = 'the signature is wrong, so the secret here is probably not the one that the sender uses'
                        where id = :id""").param("id", stripe).update();
    }

    /** The calls above belong to nobody, so the log gets people of its own. */
    private void history(Member owner, Endpoint kettle, Endpoint bikes, Endpoint coffee) {
        UUID tenant = owner.tenantId();
        jdbc.sql("delete from activity where tenant_id = :id").param("id", tenant).update();
        String host = kettle.url().replace("/flaky", "");
        done(tenant, 9 * 24, Actor.Kind.MEMBER, EMAIL, Action.MEMBER_JOINED, null, owner.id(), EMAIL, "role: Owner");
        done(tenant, 9 * 24 - 1, Actor.Kind.MEMBER, EMAIL, Action.KEY_CREATED, null, null, "shop backend",
                "may only: Send events, Open the portal");
        done(tenant, 9 * 24 - 2, Actor.Kind.API_KEY, "shop backend", Action.CONSUMER_CREATED, "shop-42", null, "shop-42",
                "name: Harbour Coffee");
        done(tenant, 8 * 24, Actor.Kind.MEMBER, EMAIL, Action.MEMBER_INVITED, null, null, "editor@example.com", "role: Editor");
        done(tenant, 8 * 24 - 1, Actor.Kind.MEMBER, "editor@example.com", Action.MEMBER_JOINED, null, null, "editor@example.com",
                "role: Editor");
        done(tenant, 8 * 24 - 3, Actor.Kind.CUSTOMER, "shop-42", Action.ENDPOINT_CREATED, "shop-42", coffee.id(), coffee.url(), "");
        done(tenant, 6 * 24, Actor.Kind.OPERATOR, "Operator", Action.LIMITS_CHANGED, null, null, "", "endpoints: 1000 → 2000");
        done(tenant, 5 * 24, Actor.Kind.SYSTEM, "SignalFerry", Action.ENDPOINT_SWITCHED_OFF, "shop-23", kettle.id(), kettle.url(),
                "the receiver has been failing for too long");
        done(tenant, 5 * 24 - 2, Actor.Kind.CUSTOMER, "shop-23", Action.ENDPOINT_CHANGED, "shop-23", kettle.id(), kettle.url(),
                "URL: " + host + "/old-sync → " + kettle.url() + "; events: every → order.*");
        done(tenant, 5 * 24 - 3, Actor.Kind.CUSTOMER, "shop-23", Action.ENDPOINT_ACTIVATED, "shop-23", kettle.id(), kettle.url(), "");
        done(tenant, 5 * 24 - 4, Actor.Kind.MEMBER, "editor@example.com", Action.DELIVERIES_REPLAYED, "shop-23", kettle.id(),
                kettle.url(), "38 deliveries since " + Difference.time(Instant.now().minus(Duration.ofDays(6))));
        done(tenant, 30, Actor.Kind.MEMBER, "editor@example.com", Action.ENDPOINT_CHANGED, "shop-31", bikes.id(), bikes.url(),
                "template added");
        done(tenant, 3, Actor.Kind.MEMBER, EMAIL, Action.SECRET_REPLACED, "shop-31", bikes.id(), bikes.url(),
                "the old one worked for another 24 hours");
    }

    private void done(UUID tenant, int hoursAgo, Actor.Kind kind, String who, Action action, @Nullable String consumer,
            @Nullable UUID subjectId, String subject, String detail) {
        Instant at = Instant.now().minus(Duration.ofHours(hoursAgo)).minusSeconds(random.nextInt(2400));
        jdbc.sql("""
                        insert into activity (id, tenant_id, at, actor_kind, actor_name, action, consumer_key, subject_id, subject, detail)
                        values (:id, :tenant, :at, :kind, :who, :action, :consumer, :subjectId, :subject, :detail)""")
                .param("id", idAt(at)).param("tenant", tenant).param("at", at.atOffset(ZoneOffset.UTC)).param("kind", kind.name())
                .param("who", who).param("action", action.name()).param("consumer", consumer).param("subjectId", subjectId)
                .param("subject", subject).param("detail", detail).update();
    }

    private void delivered(UUID tenant, Endpoint endpoint, Instant at, int attempts) {
        UUID delivery = store(tenant, endpoint, at, "SUCCEEDED", attempts, at.plusMillis(60));
        for (int number = 1; number <= attempts; number++) {
            attempt(delivery, number, number == attempts, at.plusSeconds(5L * (number - 1)));
        }
    }

    private void failed(UUID tenant, Endpoint endpoint, Instant at) {
        long[] minutes = {0, 0, 5, 35, 155, 455, 1055, 1895, 3095, 4535};
        UUID delivery = store(tenant, endpoint, at, "FAILED", minutes.length, at.plus(Duration.ofMinutes(4535)));
        for (int i = 0; i < minutes.length; i++) {
            attempt(delivery, i + 1, false, at.plus(Duration.ofMinutes(minutes[i])).plusSeconds(i == 1 ? 5 : 0));
        }
    }

    private UUID store(UUID tenant, Endpoint endpoint, Instant at, String status, int attempts, Instant completedAt) {
        UUID message = idAt(at);
        UUID delivery = idAt(at);
        String type = endpoint.eventTypes().contains("invoice.paid") ? "invoice.paid" : EVENTS.get(random.nextInt(5));
        int order = 1000 + random.nextInt(9000);
        jdbc.sql("""
                        insert into message (id, tenant_id, consumer_id, event_type, body, request_hash, created_at)
                        select :id, tenant_id, consumer_id, :type, :body, '\\x00', :at from endpoint where id = :endpoint""")
                .param("id", message).param("type", type).param("endpoint", endpoint.id()).param("at", at.atOffset(ZoneOffset.UTC))
                .param("body", """
                        {"type":"%s","timestamp":"%s","data":{"orderId":%d,"total":%d.50,"currency":"EUR"}}"""
                        .formatted(type, at, order, 5 + random.nextInt(200))).update();
        jdbc.sql("""
                        insert into delivery (id, tenant_id, message_id, endpoint_id, status, attempt_count, round_attempts,
                                              next_attempt_at, last_status_code, last_error, created_at, completed_at)
                        values (:id, :tenant, :message, :endpoint, :status, :attempts, :attempts, :at, :code, :error, :at, :completed)""")
                .param("id", delivery).param("tenant", tenant).param("message", message).param("endpoint", endpoint.id())
                .param("status", status).param("attempts", attempts).param("at", at.atOffset(ZoneOffset.UTC))
                .param("code", status.equals("FAILED") ? 503 : 200)
                .param("error", status.equals("FAILED") ? "the receiver answered 503" : null)
                .param("completed", completedAt.atOffset(ZoneOffset.UTC)).update();
        return delivery;
    }

    private void attempt(UUID delivery, int number, boolean good, Instant at) {
        jdbc.sql("""
                        insert into delivery_attempt (id, delivery_id, number, outcome, status_code, error, response_snippet,
                                                      duration_ms, started_at)
                        values (:id, :delivery, :number, :outcome, :code, :error, :snippet, :duration, :at)""")
                .param("id", idAt(at)).param("delivery", delivery).param("number", number)
                .param("outcome", good ? "DELIVERED" : "REJECTED").param("code", good ? 200 : 503)
                .param("error", good ? null : "the receiver answered 503").param("snippet", good ? "{\"received\":true}" : "Service Unavailable")
                .param("duration", 20 + random.nextInt(good ? 90 : 400)).param("at", at.atOffset(ZoneOffset.UTC)).update();
    }

    private UUID idAt(Instant time) {
        UUID lowest = Ids.lowestAt(time);
        return new UUID(lowest.getMostSignificantBits() | random.nextInt(0x1000),
                lowest.getLeastSignificantBits() | random.nextLong() >>> 2);
    }
}
