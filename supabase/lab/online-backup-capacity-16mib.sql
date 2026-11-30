-- DANPLUS-DRIVE-LAB only. Preserve every current and previous encrypted backup.
begin;
alter table danplus_backup_lab.revisions
    drop constraint revisions_envelope_check,
    drop constraint revisions_previous_envelope_check,
    add constraint revisions_envelope_check check (octet_length(envelope) between 1 and 16777216),
    add constraint revisions_previous_envelope_check check (octet_length(previous_envelope) between 1 and 16777216);
commit;
