-- News about endpoints is collected, so that an outage which many customers share is one notice and not hundreds. This is
-- what has happened to an endpoint since the last one; "noticed" is what the last one said.
alter table endpoint add column news text check (news in ('DISABLED', 'RECOVERED'));

-- When the team got its last notice about endpoints. Only used for the consumer that gets the notices.
alter table consumer add column noticed_at timestamptz;
