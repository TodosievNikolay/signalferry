-- What the body looks like for a receiver that does not understand the usual one, see BodyTemplate.
alter table endpoint
    -- JSON, as somebody has typed it; null: the event goes out as it is
    add column template            text,
    -- null: there has never been one. A delivery shows what the template makes of the event now, and with this time it can
    -- say whether an earlier attempt looked different.
    add column template_changed_at timestamptz;
