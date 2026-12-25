-- An owner can demand a second factor from the whole team, see SecondFactors.
alter table tenant add column second_factor_required boolean not null default false;
