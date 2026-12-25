package io.github.todosievnikolay.signalferry.encryption;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Encrypts everything again that another master key than the current one has encrypted, while the server works.
 *
 * <p>Several nodes can do this at the same time, because each one skips the rows that another one is working on. During
 * a rolling restart, nodes with the keys in a different order undo each other's work for a moment. That costs a little
 * time and harms nothing: every value can be read by all of them.
 */
@Component
class MasterKeyRotation implements SmartInitializingSingleton {

    static final int BATCH = 500;
    private static final Logger log = LoggerFactory.getLogger(MasterKeyRotation.class);
    private static final RowMapper<Encrypted> ENCRYPTED = (rs, row) -> new Encrypted(rs.getObject("id", UUID.class),
            rs.getObject("owner", UUID.class), rs.getBytes("value"));

    private final JdbcClient jdbc;
    private final JdbcTemplate batches;
    private final TransactionTemplate transactions;
    private final Encryption encryption;

    MasterKeyRotation(JdbcClient jdbc, JdbcTemplate batches, TransactionTemplate transactions, Encryption encryption) {
        this.jdbc = jdbc;
        this.batches = batches;
        this.transactions = transactions;
        this.encryption = encryption;
    }

    private record Encrypted(UUID id, UUID owner, byte[] value) {
    }

    /** @param last where to continue, or null if there is nothing left */
    private record Batch(int replaced, int unreadable, @Nullable UUID last) {
    }

    /**
     * @param id     the id of a master key; nobody can work out the key from it
     * @param known  false if this server does not have the key and so cannot read these values
     * @param values how many values in the database need it
     */
    record KeyUse(String id, boolean known, long values) {
    }

    /**
     * @param current the id of the key that encrypts
     * @param waiting how many values still need another key; with 0 the other keys can be removed from the settings
     * @param keys    every key that this server has or that the database needs
     */
    record Status(String current, long waiting, List<KeyUse> keys) {
    }

    /**
     * Stops the start, before the server takes any work, if a key is missing. Otherwise deliveries would use up all
     * their attempts, and nobody with a second factor could sign in.
     */
    @Override
    public void afterSingletonsInstantiated() {
        List<KeyUse> missing = status().keys().stream().filter(key -> !key.known()).toList();
        if (!missing.isEmpty()) {
            throw new IllegalStateException(missing.stream()
                    .map(key -> key.values() + " values in the database are encrypted with master key " + key.id())
                    .collect(Collectors.joining(", ")) + ". This server only has " + String.join(", ", encryption.ids())
                    + ". Add the missing key to SIGNALFERRY_OTHER_MASTER_KEYS");
        }
        for (EncryptedColumn column : EncryptedColumn.values()) {
            // these do not say which key they need, but it is the same for all of them
            jdbc.sql(column.sql("""
                            select {id} as id, {owner} as owner, {value} as value from {table}
                            where get_byte({value}, 0) = :version limit 1"""))
                    .param("version", (int) Encryption.VERSION_WITHOUT_ID).query(ENCRYPTED).optional()
                    .ifPresent(old -> encryption.decrypt(old.value(), old.owner()));
        }
        log.info("Master key {} encrypts, {} can be read", encryption.currentId(), encryption.ids());
    }

    Status status() {
        Map<String, Long> values = new LinkedHashMap<>();
        encryption.ids().forEach(id -> values.put(id, 0L));
        String counts = Arrays.stream(EncryptedColumn.values()).map(column -> column.sql("""
                select encode(substring({value} from 2 for :idBytes), 'hex') as id from {table}
                where get_byte({value}, 0) = :version""")).collect(Collectors.joining(" union all "));
        jdbc.sql("select id, count(*) as amount from (" + counts + ") as used group by id order by id")
                .param("idBytes", Encryption.ID_BYTES).param("version", (int) Encryption.VERSION)
                .query(rs -> {
                    values.put(rs.getString("id"), rs.getLong("amount"));
                });
        long waiting = 0;
        for (EncryptedColumn column : EncryptedColumn.values()) {
            waiting += jdbc.sql(column.sql("select count(*) from {table} where substring({value} from 1 for :length) <> :prefix"))
                    .param("length", encryption.currentPrefix().length).param("prefix", encryption.currentPrefix())
                    .query(Long.class).single();
        }
        return new Status(encryption.currentId(), waiting, values.entrySet().stream()
                .map(use -> new KeyUse(use.getKey(), encryption.ids().contains(use.getKey()), use.getValue())).toList());
    }

    /** The first time right after the start, then again for what was locked or came from a node with the old settings. */
    @Scheduled(fixedDelayString = "10m")
    void replaceOtherKeys() {
        for (EncryptedColumn column : EncryptedColumn.values()) {
            int replaced = 0;
            int unreadable = 0;
            UUID from = new UUID(0, 0);
            while (from != null && !Thread.currentThread().isInterrupted()) {
                UUID start = from;
                Batch batch = transactions.execute(status -> replaceBatch(column, start));
                replaced += batch.replaced();
                unreadable += batch.unreadable();
                from = batch.last();
            }
            if (replaced > 0) {
                log.info("Encrypted {} values in {} again, now with master key {}", replaced, column.table(),
                        encryption.currentId());
            }
            if (unreadable > 0) {
                log.error("{} values in {} cannot be read with any master key of this server", unreadable, column.table());
            }
        }
    }

    private Batch replaceBatch(EncryptedColumn column, UUID from) {
        List<Encrypted> found = jdbc.sql(column.sql("""
                        select {id} as id, {owner} as owner, {value} as value from {table}
                        where {id} > :from and substring({value} from 1 for :length) <> :prefix
                        order by {id} limit :batch for update skip locked"""))
                .param("from", from).param("length", encryption.currentPrefix().length)
                .param("prefix", encryption.currentPrefix()).param("batch", BATCH).query(ENCRYPTED).list();
        List<Object[]> replaced = new ArrayList<>();
        for (Encrypted old : found) {
            try {
                byte[] plain = encryption.decrypt(old.value(), old.owner());
                replaced.add(new Object[] {encryption.encrypt(plain, old.owner()), old.id()});
            } catch (IllegalStateException unreadable) {
                // it stays as it is: with the right key it may still be readable one day
            }
        }
        batches.batchUpdate(column.sql("update {table} set {value} = ? where {id} = ?"), replaced);
        return new Batch(replaced.size(), found.size() - replaced.size(), found.size() < BATCH ? null : found.getLast().id());
    }
}
