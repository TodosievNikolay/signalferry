-- What a member may do, see Role. Until now everybody could do everything, and nobody loses that here.
alter table member add column role text not null default 'OWNER' check (role in ('OWNER', 'EDITOR', 'VIEWER'));
alter table invitation add column role text not null default 'OWNER' check (role in ('OWNER', 'EDITOR', 'VIEWER'));
-- from now on the role is always a decision
alter table member alter column role drop default;
alter table invitation alter column role drop default;

-- The app on a phone that shows a new code every 30 seconds.
create table second_factor (
    member_id    uuid primary key references member on delete cascade,
    -- AES-256-GCM: whoever can read it can calculate the codes
    secret       bytea       not null,
    created_at   timestamptz not null default now(),
    -- null: the member has not entered the first code yet, so signing in does not ask for one
    confirmed_at timestamptz,
    -- the time step of the last accepted code, because a code works only once
    last_step    bigint      not null default 0
);

-- For the day when the phone is gone. Each one works once and is deleted then.
create table recovery_code (
    member_id uuid  not null references second_factor on delete cascade,
    -- SHA-256; the codes are shown once and never stored
    code_hash bytea not null,
    primary key (member_id, code_hash)
);
