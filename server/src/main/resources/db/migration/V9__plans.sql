alter table tenant
    -- One of signalferry.plans. Null means the first of them, or nothing if this installation has no plans.
    add column plan               text,
    -- null: what the plan says, and without a plan there is no such limit
    add column messages_per_month bigint check (messages_per_month > 0);

-- How many messages a tenant has stored in a calendar month (UTC); the sum of all slots counts. With a single row, all
-- messages of a tenant would have to wait for each other.
create table message_count (
    tenant_id uuid     not null references tenant on delete cascade,
    month     date     not null,
    slot      smallint not null,
    messages  bigint   not null,
    primary key (tenant_id, month, slot)
) with (fillfactor = 50);

-- Of the months before, some messages are deleted already.
insert into message_count (tenant_id, month, slot, messages)
select tenant_id, date_trunc('month', now() at time zone 'UTC')::date, 0, count(*)
from message
where created_at >= date_trunc('month', now() at time zone 'UTC') at time zone 'UTC'
group by tenant_id;

-- What the owners have been told about their messages. A new limit is news again.
create table usage_warning (
    tenant_id     uuid   not null references tenant on delete cascade,
    month         date   not null,
    monthly_limit bigint not null,
    percent       int    not null,
    primary key (tenant_id, month, monthly_limit, percent)
);
