-- LAB only. Remove this feature's schema after stopping its request handler.
begin;
drop table danplus_recovery_lab.owner_state;
drop schema danplus_recovery_lab;
commit;
