-- Events with the same ordering key reach an endpoint one after the other. They stand in a line, see DeliveryLines.
alter table message
    add column ordering_key text;

create sequence delivery_turn;
alter table delivery
    add column ordering_key text,
    -- the place in the line; it comes from a sequence and not from a clock, because the clocks of two nodes differ
    add column turn         bigint,
    -- somebody else in the line comes first
    add column blocked      boolean not null default false,
    add constraint delivery_in_line check (
        case when ordering_key is null then turn is null and not blocked else turn is not null end);

-- the queue contains only what may be sent, so a long line does not make the search for due deliveries slower
drop index delivery_queue;
create index delivery_queue on delivery (endpoint_id, next_attempt_at) where status = 'PENDING' and not blocked;
create index delivery_line on delivery (endpoint_id, ordering_key, turn)
    where status = 'PENDING' and ordering_key is not null;
-- whatever the code does: never two at once
create unique index delivery_first_in_line on delivery (endpoint_id, ordering_key)
    where status = 'PENDING' and ordering_key is not null and not blocked;
