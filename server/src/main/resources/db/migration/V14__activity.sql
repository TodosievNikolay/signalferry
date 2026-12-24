-- Who has changed what. The entries stay when a member, a key or a consumer is deleted, so they contain names and no
-- foreign keys to them.
create table activity (
    id           uuid primary key,
    tenant_id    uuid        not null references tenant (id) on delete cascade,
    at           timestamptz not null default now(),
    actor_kind   text        not null,
    actor_id     uuid,
    actor_name   text        not null,
    action       text        not null,
    consumer_key text,
    subject_id   uuid,
    subject      text        not null,
    detail       text        not null
);

create index activity_of_tenant on activity (tenant_id, id desc);
create index activity_of_consumer on activity (tenant_id, consumer_key, id desc) where consumer_key is not null;
