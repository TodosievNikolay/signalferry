-- JSON as in the API: a list of conditions that an event has to fulfil; null if the endpoint gets every event of its types
alter table endpoint add column conditions text;
