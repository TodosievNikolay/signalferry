-- Where events come in that somebody else has sent, for example GitHub or Stripe. They become messages of the consumer.
create table source (
    id               uuid primary key,
    tenant_id        uuid        not null references tenant on delete cascade,
    consumer_id      uuid        not null references consumer on delete cascade,
    -- the beginning of the names of its events, so endpoints can choose "github.*"
    name             text        not null,
    -- a name of Sender: how the signature is checked, and where the request says what has happened
    sender           text        not null,
    -- encrypted; null until somebody has typed in what the sender shows, and until then everything is refused
    secret           bytea,
    created_at       timestamptz not null default now(),
    -- exact to about a minute, so that not every event needs a second write
    last_received_at timestamptz,
    last_refused_at  timestamptz,
    last_refusal     text,
    unique (consumer_id, name)
);

create index source_of_tenant on source (tenant_id);
