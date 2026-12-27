-- What every request to this endpoint carries in addition, for example the key of its server.
alter table endpoint
    add column header_names text[] not null default '{}',
    -- encrypted, the names and values together; null if there are none
    add column headers      bytea,
    add constraint headers_have_names check ((headers is null) = (cardinality(header_names) = 0));
