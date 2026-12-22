-- A person who signs in to the dashboard. Everybody belongs to one tenant and has the same rights in it.
create table member (
    id            uuid primary key,
    tenant_id     uuid        not null references tenant on delete cascade,
    -- always lower case, see Emails
    email         text        not null unique,
    password_hash text        not null,
    created_at    timestamptz not null default now()
);
create index member_by_tenant on member (tenant_id);

create table invitation (
    id         uuid primary key,
    tenant_id  uuid        not null references tenant on delete cascade,
    email      text        not null,
    -- SHA-256 of the token in the link; the link itself is shown once and never stored
    token_hash bytea       not null unique,
    created_at timestamptz not null default now(),
    expires_at timestamptz not null
);
create index invitation_by_tenant on invitation (tenant_id);

-- How often somebody tried to sign in or sign up during the current time window.
create table throttle (
    -- a hash, because people sometimes type their password into the email field
    key            bytea primary key,
    tries          int         not null,
    window_ends_at timestamptz not null
);

-- The tables of Spring Session (schema-postgresql.sql), only the names differ.
create table dashboard_session (
    primary_id            char(36) primary key,
    session_id            char(36) not null,
    creation_time         bigint   not null,
    last_access_time      bigint   not null,
    max_inactive_interval int      not null,
    expiry_time           bigint   not null,
    principal_name        varchar(100)
);
create unique index dashboard_session_by_id on dashboard_session (session_id);
create index dashboard_session_by_expiry on dashboard_session (expiry_time);
create index dashboard_session_by_principal on dashboard_session (principal_name);

create table dashboard_session_attributes (
    session_primary_id char(36)     not null references dashboard_session on delete cascade,
    attribute_name     varchar(200) not null,
    attribute_bytes    bytea        not null,
    primary key (session_primary_id, attribute_name)
);

-- "Show me what failed" and "which endpoints have problems" for one tenant
create index delivery_failed on delivery (tenant_id, id desc) where status = 'FAILED';
create index endpoint_by_tenant on endpoint (tenant_id);
