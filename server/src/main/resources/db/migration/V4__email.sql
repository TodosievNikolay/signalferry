alter table member
    -- null: nobody has shown yet that this address belongs to the member
    add column email_confirmed_at timestamptz,
    add column wants_warnings     boolean not null default true;

alter table invitation
    -- false: the link was given to somebody else first, so using it says nothing about the address
    add column emailed boolean not null default false;

-- Links for one member: to set a new password or to confirm the address. Like an invitation, a link works once.
create table member_link (
    -- SHA-256 of the token in the link
    token_hash bytea primary key,
    member_id  uuid        not null references member on delete cascade,
    purpose    text        not null check (purpose in ('RESET_PASSWORD', 'CONFIRM_EMAIL')),
    emailed    boolean     not null,
    expires_at timestamptz not null
);
create index member_link_by_member on member_link (member_id);

-- Emails that wait for the mail server. A row is deleted as soon as the server has accepted it.
create table mail (
    id              uuid primary key,
    recipient       text        not null,
    subject         text        not null,
    -- AES-256-GCM: the text can contain a link that opens an account
    body            bytea       not null,
    attempts        int         not null default 0,
    next_attempt_at timestamptz not null default now(),
    -- later nobody needs it any more, for example because the link in it has ended
    expires_at      timestamptz not null
);
create index mail_by_time on mail (next_attempt_at);

-- What the team has been told about this endpoint; null again as soon as the endpoint works
alter table endpoint add column reported text check (reported in ('FAILING', 'DISABLED'));
update endpoint set reported = 'DISABLED' where status = 'DISABLED';
alter table tenant add column warned_at timestamptz;
