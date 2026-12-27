-- The one consumer that is the tenant's own team. It gets what SignalFerry itself has to say.
alter table consumer add column notices boolean not null default false;
create unique index consumer_for_notices on consumer (tenant_id) where notices;

-- What the notices have said about this endpoint; null again as soon as it works. The emails have their own column, because
-- they come later than the notices and go to other people.
alter table endpoint add column noticed text check (noticed in ('FAILING', 'DISABLED'));

alter table usage_warning
    add column channel text not null default 'EMAIL' check (channel in ('EMAIL', 'NOTICE')),
    drop constraint usage_warning_pkey,
    add primary key (tenant_id, month, monthly_limit, percent, channel);
