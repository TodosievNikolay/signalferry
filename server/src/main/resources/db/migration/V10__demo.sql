-- Somebody who tries out the demo on the start page: a consumer of the demo tenant with one endpoint, both deleted after
-- an hour together with everything they have sent.
create table demo_visit (
    consumer_id   uuid        primary key references consumer on delete cascade,
    endpoint_id   uuid        not null unique references endpoint on delete cascade,
    -- SHA-256 of the cookie
    token_hash    bytea       not null unique,
    -- what the visitor has chosen: whether the receiver answers with an error
    receiver_down boolean     not null default false,
    created_at    timestamptz not null default now()
);
create index demo_visit_by_age on demo_visit (created_at);
