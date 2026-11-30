-- Apply separately, only to DANPLUS-DRIVE-LAB (thqbxidirbqvbtbfaudc).
begin;
create schema danplus_backup_lab;
revoke all on schema danplus_backup_lab from public, anon, authenticated;
grant usage on schema danplus_backup_lab to service_role;

create table danplus_backup_lab.revisions (
    owner_id uuid primary key,
    revision uuid not null,
    saved_at timestamptz not null,
    envelope text not null check (octet_length(envelope) between 1 and 2097152),
    sha256 text not null check (sha256 = encode(sha256(convert_to(envelope, 'UTF8')), 'hex')),
    previous_revision uuid,
    previous_saved_at timestamptz,
    previous_envelope text check (octet_length(previous_envelope) between 1 and 2097152),
    previous_sha256 text check (previous_sha256 = encode(sha256(convert_to(previous_envelope, 'UTF8')), 'hex')),
    check (num_nonnulls(previous_revision, previous_saved_at, previous_envelope, previous_sha256) in (0, 4))
);
alter table danplus_backup_lab.revisions enable row level security;
revoke all on danplus_backup_lab.revisions from public, anon, authenticated;
grant select, insert, update on danplus_backup_lab.revisions to service_role;

create function public.danplus_backup_read(p_owner uuid, p_slot text)
returns jsonb language sql stable security invoker set search_path = '' as $$
    select case p_slot
        when 'meta' then jsonb_build_object(
            'revision', revision, 'savedAt', saved_at, 'sha256', sha256,
            'previousRevision', previous_revision, 'previousSavedAt', previous_saved_at)
        when 'current' then jsonb_build_object(
            'revision', revision, 'savedAt', saved_at, 'sha256', sha256, 'envelope', envelope)
        when 'previous' then case when previous_revision is not null then jsonb_build_object(
            'revision', previous_revision, 'savedAt', previous_saved_at,
            'sha256', previous_sha256, 'envelope', previous_envelope) end
    end
    from danplus_backup_lab.revisions where owner_id = p_owner
$$;

create function public.danplus_backup_save(p_owner uuid, p_expected uuid, p_envelope text, p_sha256 text)
returns jsonb language plpgsql security invoker set search_path = '' as $$
declare
    committed danplus_backup_lab.revisions%rowtype;
    next_revision uuid := gen_random_uuid();
begin
    if p_expected is null then
        insert into danplus_backup_lab.revisions(owner_id, revision, saved_at, envelope, sha256)
        values (p_owner, next_revision, clock_timestamp(), p_envelope, p_sha256)
        on conflict (owner_id) do nothing
        returning * into committed;
    else
        update danplus_backup_lab.revisions
        set revision = next_revision, saved_at = clock_timestamp(), envelope = p_envelope, sha256 = p_sha256,
            previous_revision = revision, previous_saved_at = saved_at,
            previous_envelope = envelope, previous_sha256 = sha256
        where owner_id = p_owner and revision = p_expected
        returning * into committed;
    end if;
    if not found then return null; end if;
    -- Read the stored row under the write lock before the RPC transaction can publish it.
    select * into strict committed from danplus_backup_lab.revisions
    where owner_id = p_owner and revision = next_revision;
    if committed.envelope is distinct from p_envelope or committed.sha256 is distinct from p_sha256
       or encode(sha256(convert_to(committed.envelope, 'UTF8')), 'hex') is distinct from p_sha256 then
        raise exception 'backup readback failed';
    end if;
    return jsonb_build_object('revision', committed.revision, 'savedAt', committed.saved_at,
        'sha256', committed.sha256, 'previousRevision', committed.previous_revision,
        'previousSavedAt', committed.previous_saved_at);
end
$$;

revoke all on function public.danplus_backup_read(uuid, text),
    public.danplus_backup_save(uuid, uuid, text, text) from public, anon, authenticated;
grant execute on function public.danplus_backup_read(uuid, text),
    public.danplus_backup_save(uuid, uuid, text, text) to service_role;
commit;
