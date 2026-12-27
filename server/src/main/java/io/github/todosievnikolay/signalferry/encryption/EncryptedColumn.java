package io.github.todosievnikolay.signalferry.encryption;

/** Every place in the database that needs a master key. A test compares this list with the columns that exist. */
enum EncryptedColumn {

    SIGNING_SECRETS("endpoint_secret", "id", "endpoint_id", "ciphertext"),
    EMAILS("mail", "id", "id", "body"),
    SECOND_FACTORS("second_factor", "member_id", "member_id", "secret"),
    /** Null as long as nobody has typed it in. */
    SECRETS_OF_SENDERS("source", "id", "id", "secret"),
    /** Null for an endpoint without headers of its own. */
    HEADERS_OF_ENDPOINTS("endpoint", "id", "id", "headers");

    private final String table;
    private final String id;
    private final String owner;
    private final String value;

    /** @param owner the column with the id that {@link Encryption} authenticates together with the value */
    EncryptedColumn(String table, String id, String owner, String value) {
        this.table = table;
        this.id = id;
        this.owner = owner;
        this.value = value;
    }

    String table() {
        return table;
    }

    String value() {
        return value;
    }

    /** Fills in the names, which are constants of this class and never input of anybody. */
    String sql(String template) {
        return template.replace("{table}", table).replace("{id}", id).replace("{owner}", owner).replace("{value}", value);
    }
}
