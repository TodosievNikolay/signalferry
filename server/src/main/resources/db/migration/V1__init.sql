-- A tenant is a company that uses SignalFerry. Every other row belongs to exactly one tenant.
create table tenant (
    id         uuid primary key,
    name       text        not null,
    created_at timestamptz not null default now()
);

create table api_key (
    id         uuid primary key,
    tenant_id  uuid        not null references tenant on delete cascade,
    name       text        not null,
    -- the first characters of the key, so that people can tell keys apart
    prefix     text        not null,
    -- SHA-256 of the key; the key itself is shown once and never stored
    key_hash   bytea       not null unique,
    created_at timestamptz not null default now(),
    revoked_at timestamptz
);
create index api_key_by_tenant on api_key (tenant_id);

-- A consumer is a customer of the tenant: the party that receives webhooks.
create table consumer (
    id         uuid primary key,
    tenant_id  uuid        not null references tenant on delete cascade,
    -- the tenant's own id of this customer, so the tenant has no mapping to store
    key        text        not null,
    name       text        not null,
    created_at timestamptz not null default now(),
    unique (tenant_id, key)
);

create table endpoint (
    id                   uuid primary key,
    tenant_id            uuid        not null references tenant on delete cascade,
    consumer_id          uuid        not null references consumer on delete cascade,
    url                  text        not null,
    description          text        not null,
    -- empty: every event; otherwise exact names or prefixes such as 'invoice.*'
    event_types          text[]      not null,
    status               text        not null check (status in ('ACTIVE', 'PAUSED', 'DISABLED')),
    status_reason        text,
    -- circuit breaker state, shared by all dispatcher nodes
    consecutive_failures int         not null default 0,
    failing_since        timestamptz,
    circuit_open_until   timestamptz,
    created_at           timestamptz not null default now(),
    updated_at           timestamptz not null default now()
);
create index endpoint_by_consumer on endpoint (consumer_id);

create table endpoint_secret (
    id          uuid primary key,
    endpoint_id uuid        not null references endpoint on delete cascade,
    -- AES-256-GCM, see SecretCipher
    ciphertext  bytea       not null,
    created_at  timestamptz not null default now(),
    -- set when the secret is rotated out; until then both secrets sign every request
    expires_at  timestamptz
);
create index endpoint_secret_by_endpoint on endpoint_secret (endpoint_id);

create table message (
    id              uuid primary key,
    tenant_id       uuid        not null references tenant on delete cascade,
    consumer_id     uuid        not null references consumer on delete cascade,
    event_type      text        not null,
    -- the exact text that is signed and sent; jsonb would reorder keys and change numbers
    body            text        not null,
    idempotency_key text,
    request_hash    bytea       not null,
    created_at      timestamptz not null default now()
);
create unique index message_idempotency on message (consumer_id, idempotency_key) where idempotency_key is not null;
create index message_by_consumer on message (consumer_id, id desc);

-- One message for one endpoint. This table is also the work queue.
create table delivery (
    id               uuid primary key,
    tenant_id        uuid        not null references tenant on delete cascade,
    message_id       uuid        not null references message on delete cascade,
    endpoint_id      uuid        not null references endpoint on delete cascade,
    status           text        not null check (status in ('PENDING', 'SUCCEEDED', 'FAILED')),
    -- attempts made in total, and attempts since the last manual replay (position in the retry schedule)
    attempt_count    int         not null default 0,
    round_attempts   int         not null default 0,
    -- when the delivery becomes visible to dispatchers; a claim moves it to the end of the lease
    next_attempt_at  timestamptz not null default now(),
    -- fencing token of the dispatcher that currently owns the delivery
    lease_id         uuid,
    last_status_code int,
    last_error       text,
    created_at       timestamptz not null default now(),
    completed_at     timestamptz,
    unique (message_id, endpoint_id)
);
-- the queue index holds only unfinished work, so it stays small however long the history gets
create index delivery_queue on delivery (endpoint_id, next_attempt_at) where status = 'PENDING';
create index delivery_by_endpoint on delivery (endpoint_id, id desc);
create index delivery_by_tenant on delivery (tenant_id, id desc);

create table delivery_attempt (
    id               uuid primary key,
    delivery_id      uuid        not null references delivery on delete cascade,
    number           int         not null,
    outcome          text        not null,
    status_code      int,
    error            text,
    response_snippet text,
    duration_ms      int         not null,
    started_at       timestamptz not null
);
create index delivery_attempt_by_delivery on delivery_attempt (delivery_id, number);
