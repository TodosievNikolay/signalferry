package io.github.todosievnikolay.signalferry.encryption;

import static io.github.todosievnikolay.signalferry.encryption.EncryptionTest.NEW;
import static io.github.todosievnikolay.signalferry.encryption.EncryptionTest.OLD;
import static io.github.todosievnikolay.signalferry.encryption.EncryptionTest.with;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.account.SecondFactors;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.DashboardTest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/** The server of this test has only the old key. The rotations here work like nodes with other settings. */
@DashboardTest
class MasterKeyRotationIT {

    @LocalServerPort
    private int port;
    @Autowired
    private Encryption encryption;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private JdbcTemplate batches;
    @Autowired
    private TransactionTemplate transactions;
    @Autowired
    private AccountService accounts;
    @Autowired
    private SecondFactors secondFactors;

    @BeforeEach
    @AfterEach
    void backToTheOldKey() {
        jdbc.sql("delete from mail").update();
        node(OLD, NEW).replaceOtherKeys();
    }

    private MasterKeyRotation node(String masterKey, String... others) {
        return new MasterKeyRotation(jdbc, batches, transactions, with(masterKey, others));
    }

    private UUID mail(byte[] encrypted, UUID id) {
        jdbc.sql("""
                        insert into mail (id, recipient, subject, body, expires_at)
                        values (:id, 'a@example.com', 's', :body, now() + interval '1 day')""")
                .param("id", id).param("body", encrypted).update();
        return id;
    }

    private UUID mail(Encryption writer, String text) {
        UUID id = Ids.next();
        return mail(writer.encrypt(text.getBytes(StandardCharsets.UTF_8), id), id);
    }

    private byte[] body(UUID mail) {
        return jdbc.sql("select body from mail where id = :id").param("id", mail).query(byte[].class).single();
    }

    @Test
    void everythingMovesToTheNewKeyAndKeepsItsValue() {
        Api api = Api.newTenant(port);
        api.createConsumer("shop");
        Api.CreatedEndpoint endpoint = api.createEndpoint("shop", "https://example.com/hooks");
        String second = Api.expect(200, api.post("/v1/consumers/shop/endpoints/" + endpoint.id() + "/rotate-secret", "{}"))
                .json().get("secret").asString();
        Api.expect(200, api.patch("/v1/consumers/shop/endpoints/" + endpoint.id(), "{\"headers\":{\"X-Key\":\"k\"}}"));
        Member member = accounts.signUp("Acme", UUID.randomUUID() + "@example.com", Browser.PASSWORD);
        String key = secondFactors.start(member, Browser.PASSWORD).key().replace(" ", "");
        UUID mail = mail(encryption, "hello");
        UUID older = Ids.next();
        mail(EncryptionTest.withoutId(encryption.encrypt("older".getBytes(StandardCharsets.UTF_8), older)), older);
        JsonNode source = Api.expect(201, api.post("/v1/consumers/shop/sources", "{\"name\":\"github\",\"sender\":\"GITHUB\"}")).json();
        UUID sourceId = UUID.fromString(source.at("/source/id").asString());
        // this one has no secret yet
        Api.expect(201, api.post("/v1/consumers/shop/sources", "{\"name\":\"stripe\",\"sender\":\"STRIPE\"}"));
        MasterKeyRotation node = node(NEW, OLD);
        assertThat(node.status().waiting()).isGreaterThanOrEqualTo(7);

        node.replaceOtherKeys();

        Encryption newKey = with(NEW);
        assertThat(node.status().waiting()).isZero();
        assertThat(node.status().keys()).element(1).isEqualTo(new MasterKeyRotation.KeyUse(encryption.currentId(), true, 0));
        List<String> secrets = jdbc.sql("select ciphertext from endpoint_secret where endpoint_id = :id order by created_at")
                .param("id", endpoint.id()).query(byte[].class).list().stream()
                .map(value -> SigningSecret.ofBytes(newKey.decrypt(value, endpoint.id())).serialize()).toList();
        assertThat(secrets).containsExactly(endpoint.secret(), second);
        byte[] secret = jdbc.sql("select secret from second_factor where member_id = :id").param("id", member.id())
                .query(byte[].class).single();
        assertThat(newKey.decrypt(secret, member.id())).hasSize(key.length() * 5 / 8);
        byte[] ofSender = jdbc.sql("select secret from source where id = :id").param("id", sourceId).query(byte[].class).single();
        assertThat(newKey.decrypt(ofSender, sourceId)).asString().isEqualTo(source.get("secret").asString());
        byte[] headers = jdbc.sql("select headers from endpoint where id = :id").param("id", endpoint.id()).query(byte[].class).single();
        assertThat(newKey.decrypt(headers, endpoint.id())).asString().isEqualTo("{\"X-Key\":\"k\"}");
        assertThat(newKey.decrypt(body(mail), mail)).asString().isEqualTo("hello");
        assertThat(newKey.decrypt(body(older), older)).asString().isEqualTo("older");
        // nothing needs the old key any more
        assertThatCode(() -> node(NEW).afterSingletonsInstantiated()).doesNotThrowAnyException();
    }

    @Test
    void moreValuesThanOneBatchAreAllReplaced() {
        List<Object[]> rows = new ArrayList<>();
        for (int i = 0; i < 2 * MasterKeyRotation.BATCH; i++) {
            UUID id = Ids.next();
            rows.add(new Object[] {id, encryption.encrypt(new byte[] {1}, id)});
        }
        batches.batchUpdate("insert into mail (id, recipient, subject, body, expires_at) values (?, 'a', 's', ?, now())", rows);

        node(NEW, OLD).replaceOtherKeys();

        assertThat(node(NEW, OLD).status().waiting()).isZero();
    }

    @Test
    void aLockedRowIsLeftForTheNextTime() {
        UUID locked = mail(encryption, "locked");
        UUID free = mail(encryption, "free");
        MasterKeyRotation node = node(NEW, OLD);

        transactions.executeWithoutResult(status -> {
            jdbc.sql("select 1 from mail where id = :id for update").param("id", locked).query(Integer.class).single();
            Thread other = Thread.ofPlatform().start(node::replaceOtherKeys);
            assertThat(joined(other)).as("it does not wait for the lock").isTrue();
        });

        assertThat(with(NEW).decrypt(body(free), free)).asString().isEqualTo("free");
        assertThat(encryption.decrypt(body(locked), locked)).asString().isEqualTo("locked");
        node.replaceOtherKeys();
        assertThat(with(NEW).decrypt(body(locked), locked)).asString().isEqualTo("locked");
    }

    private static boolean joined(Thread thread) {
        try {
            return thread.join(Duration.ofSeconds(10));
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    void aBrokenValueStaysAsItIsAndDoesNotStopTheOthers() {
        UUID broken = Ids.next();
        byte[] ofAnotherRow = encryption.encrypt(new byte[] {1}, UUID.randomUUID());
        mail(ofAnotherRow, broken);
        UUID good = mail(encryption, "good");
        MasterKeyRotation node = node(NEW, OLD);

        node.replaceOtherKeys();

        assertThat(body(broken)).isEqualTo(ofAnotherRow);
        assertThat(with(NEW).decrypt(body(good), good)).asString().isEqualTo("good");
        assertThat(node.status().waiting()).isEqualTo(1);
    }

    @Test
    void theServerDoesNotStartWithoutAKeyThatIsNeeded() {
        UUID mail = mail(encryption, "text");

        assertThatThrownBy(() -> node(NEW).afterSingletonsInstantiated()).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("master key " + encryption.currentId())
                .hasMessageContaining("SIGNALFERRY_OTHER_MASTER_KEYS").hasMessageNotContaining(OLD).hasMessageNotContaining(NEW);
        assertThatCode(() -> node(NEW, OLD).afterSingletonsInstantiated()).doesNotThrowAnyException();

        // the same for a value from before the ids; everything else has the new key already
        node(NEW, OLD).replaceOtherKeys();
        jdbc.sql("update mail set body = :body where id = :id").param("id", mail)
                .param("body", EncryptionTest.withoutId(encryption.encrypt(new byte[] {1}, mail))).update();
        assertThatThrownBy(() -> node(NEW).afterSingletonsInstantiated()).hasMessageContaining("SIGNALFERRY_OTHER_MASTER_KEYS");
        assertThatCode(() -> node(NEW, OLD).afterSingletonsInstantiated()).doesNotThrowAnyException();
    }

    @Test
    void theOperatorSeesWhichKeysAreNeeded() {
        mail(encryption, "old");
        mail(with(NEW), "new");

        JsonNode status = Api.expect(200, new Api(port, Api.ADMIN_TOKEN).get("/admin/master-keys")).json();

        assertThat(status.get("current").asString()).isEqualTo(encryption.currentId());
        assertThat(status.get("waiting").asLong()).isEqualTo(1);
        assertThat(status.at("/keys/0/known").asBoolean()).isTrue();
        assertThat(status.at("/keys/1/id").asString()).isEqualTo(with(NEW).currentId());
        assertThat(status.at("/keys/1/known").asBoolean()).isFalse();
        assertThat(status.at("/keys/1/values").asLong()).isEqualTo(1);
        assertThat(status.toString()).doesNotContain(OLD, NEW);
        assertThat(Api.newTenant(port).get("/admin/master-keys").status()).isEqualTo(401);
    }

    /** Binary columns are hashes or encrypted. Whoever adds one has to decide here which of the two it is. */
    @Test
    void noEncryptedColumnIsForgotten() {
        List<String> known = new ArrayList<>(List.of("api_key.key_hash", "message.request_hash", "invitation.token_hash",
                "member_link.token_hash", "portal_access.token_hash", "recovery_code.code_hash", "throttle.key",
                "dashboard_session_attributes.attribute_bytes", "demo_visit.token_hash"));
        Arrays.stream(EncryptedColumn.values()).forEach(column -> known.add(column.table() + "." + column.value()));

        assertThat(jdbc.sql("""
                        select table_name || '.' || column_name from information_schema.columns
                        where table_schema = 'public' and data_type = 'bytea'""").query(String.class).list())
                .containsExactlyInAnyOrderElementsOf(known);
    }
}
