-- What a key may do, and whether somebody still uses it.
alter table api_key
    -- names of KeyRight; null: everything, like all keys that are older than this column
    add column rights       text[] check (cardinality(rights) > 0),
    -- exact to about a minute; null: not used since this column exists
    add column last_used_at timestamptz;
