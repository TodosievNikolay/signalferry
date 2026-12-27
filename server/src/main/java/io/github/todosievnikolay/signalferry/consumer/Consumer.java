package io.github.todosievnikolay.signalferry.consumer;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.Instant;
import java.util.UUID;

/**
 * A customer of yours who receives webhooks.
 *
 * @param key        your own id of this customer
 * @param forNotices whether it is no customer but the team of the tenant, see {@code NoticeType}
 */
public record Consumer(@JsonIgnore UUID id, String key, String name, Instant createdAt, @JsonIgnore boolean forNotices) {

    public static final String KEY_PATTERN = "[A-Za-z0-9][A-Za-z0-9._-]{0,99}";
}
