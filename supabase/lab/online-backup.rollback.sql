-- Reversal deletes the LAB backup data. Apply only to thqbxidirbqvbtbfaudc.
begin;
drop function public.danplus_backup_save(uuid, uuid, text, text);
drop function public.danplus_backup_read(uuid, text);
drop table danplus_backup_lab.revisions;
drop schema danplus_backup_lab;
commit;
