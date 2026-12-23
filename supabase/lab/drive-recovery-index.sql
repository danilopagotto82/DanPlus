-- LAB only. Apply to a disposable database with a dedicated trusted backend connection.
begin;
create schema danplus_recovery_lab;
revoke all on schema danplus_recovery_lab from public;

create table danplus_recovery_lab.owner_state (
    owner_id uuid primary key,
    state jsonb not null check (jsonb_typeof(state) = 'object')
);
alter table danplus_recovery_lab.owner_state enable row level security;
revoke all on table danplus_recovery_lab.owner_state from public;
commit;
