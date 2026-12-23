-- A test can carry the example of a real event. People who look for that event later must be able to tell them apart.
alter table message add column test boolean not null default false;
