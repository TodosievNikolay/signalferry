-- What the operator allows this tenant. Null means the default of the installation, see signalferry.limits.
alter table tenant
    add column messages_per_second int check (messages_per_second > 0),
    add column max_endpoints       int check (max_endpoints > 0),
    add column max_payload_bytes   int check (max_payload_bytes > 0),
    add column retention_days      int check (retention_days > 0);

-- How many messages a tenant may send right now; it fills up again with time, see MessageAllowance.
-- Unlogged: written often, and after a crash of the database everybody simply starts with a full allowance.
create unlogged table message_allowance (
    tenant_id   uuid primary key references tenant on delete cascade,
    tokens      double precision not null,
    refilled_at timestamptz      not null
);
