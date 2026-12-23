-- Roll back only when all existing encrypted copies fit the original limit.
-- Constraint validation aborts this transaction if a larger backup exists.
begin;
alter table danplus_backup_lab.revisions
    drop constraint revisions_envelope_check,
    drop constraint revisions_previous_envelope_check,
    add constraint revisions_envelope_check check (octet_length(envelope) between 1 and 2097152),
    add constraint revisions_previous_envelope_check check (octet_length(previous_envelope) between 1 and 2097152);
commit;
