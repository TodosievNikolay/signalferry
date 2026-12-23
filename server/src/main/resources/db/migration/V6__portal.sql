-- How a customer of a tenant gets into the portal: with a link, and after that with a session in the browser.
create table portal_access (
    -- SHA-256 of the token in the link or in the cookie
    token_hash  bytea primary key,
    -- so that a link is no cookie and a cookie is no link
    kind        text        not null check (kind in ('LINK', 'SESSION')),
    consumer_id uuid        not null references consumer on delete cascade,
    -- where the tenant wants the customer to go afterwards
    return_url  text,
    expires_at  timestamptz not null
);
create index portal_access_by_consumer on portal_access (consumer_id);
