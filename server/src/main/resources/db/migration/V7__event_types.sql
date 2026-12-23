-- What the events of a tenant mean, for its customers who choose among them in the portal. This list only describes: an
-- event that is missing here is delivered all the same.
create table event_type (
    tenant_id   uuid not null references tenant on delete cascade,
    -- the same order everywhere, whatever the language of the database is
    name        text collate "C" not null,
    description text not null,
    -- JSON, or null
    example     text,
    primary key (tenant_id, name)
);
