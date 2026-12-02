-- Member 2: Healthcare & Accessibility core schema (Security-Hardened)
-- Targets: shared development Supabase PostgreSQL (PG 15+).
-- Enforces:
--   1. Explicit table creation inside a transaction (fails loudly on schema conflicts).
--   2. Composite (owner_id, id) foreign keys on child tables to prevent cross-owner references.
--   3. Least-privilege grants (anon/public revoked; reminder_draft_confirmations is SELECT-only for authenticated).
--   4. Server-only SECURITY DEFINER confirmation RPC restricted exclusively to service_role.
--   5. Non-replayable consumed drafts after reminder deletion via ON DELETE SET NULL (reminder_id).
--   6. Real IANA timezone validation via pg_catalog.pg_timezone_names trigger.

begin;

create extension if not exists pgcrypto;

-- Shared updated_at trigger function (security invoker, hardened search_path)
create or replace function public.healthcare_set_updated_at()
returns trigger
language plpgsql
security invoker
set search_path = ''
as $$
begin
    new.updated_at := now();
    return new;
end;
$$;

revoke all on function public.healthcare_set_updated_at() from public, anon;

-- Real IANA timezone validator using PostgreSQL's pg_timezone_names catalog
create or replace function public.healthcare_validate_timezone()
returns trigger
language plpgsql
security invoker
set search_path = ''
as $$
begin
    if new.timezone is null or not exists (
        select 1 from pg_catalog.pg_timezone_names where name = trim(new.timezone)
    ) then
        raise exception 'INVALID_INPUT: unsupported IANA timezone' using errcode = '22023';
    end if;
    new.timezone := trim(new.timezone);
    return new;
end;
$$;

revoke all on function public.healthcare_validate_timezone() from public, anon;

-- 1. Trusted Contacts
create table public.trusted_contacts (
    id uuid primary key default gen_random_uuid(),
    owner_id uuid not null references auth.users(id) on delete cascade,
    contact_name text not null constraint chk_trusted_contacts_name check (char_length(trim(contact_name)) between 1 and 120),
    phone_number text not null constraint chk_trusted_contacts_phone check (phone_number ~ '^\+?[0-9][0-9\-\s]{5,24}$'),
    relationship text null constraint chk_trusted_contacts_relationship check (relationship is null or char_length(trim(relationship)) <= 80),
    is_primary boolean not null default false,
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

create unique index idx_trusted_contacts_one_primary_per_owner
    on public.trusted_contacts (owner_id)
    where is_primary = true;

create index idx_trusted_contacts_owner
    on public.trusted_contacts (owner_id);

create trigger trg_trusted_contacts_updated_at
    before update on public.trusted_contacts
    for each row
    execute function public.healthcare_set_updated_at();

alter table public.trusted_contacts enable row level security;

create policy "trusted_contacts_select_own"
    on public.trusted_contacts for select
    to authenticated
    using (auth.uid() = owner_id);

create policy "trusted_contacts_insert_own"
    on public.trusted_contacts for insert
    to authenticated
    with check (auth.uid() = owner_id);

create policy "trusted_contacts_update_own"
    on public.trusted_contacts for update
    to authenticated
    using (auth.uid() = owner_id)
    with check (auth.uid() = owner_id);

create policy "trusted_contacts_delete_own"
    on public.trusted_contacts for delete
    to authenticated
    using (auth.uid() = owner_id);

-- Atomic primary contact switcher (security invoker: relies on RLS)
create or replace function public.set_primary_trusted_contact(p_contact_id uuid)
returns public.trusted_contacts
language plpgsql
security invoker
set search_path = ''
as $$
declare
    v_owner_id uuid := auth.uid();
    v_updated public.trusted_contacts;
begin
    if v_owner_id is null then
        raise exception 'UNAUTHORIZED' using errcode = '42501';
    end if;

    update public.trusted_contacts
    set is_primary = false
    where owner_id = v_owner_id
      and id <> p_contact_id
      and is_primary = true;

    update public.trusted_contacts
    set is_primary = true
    where owner_id = v_owner_id
      and id = p_contact_id
    returning * into v_updated;

    if not found then
        raise exception 'NOT_FOUND' using errcode = 'P0002';
    end if;

    return v_updated;
end;
$$;

revoke all on function public.set_primary_trusted_contact(uuid) from public, anon;
grant execute on function public.set_primary_trusted_contact(uuid) to authenticated;

-- 2. Medicine Reminders
create table public.medicine_reminders (
    id uuid primary key default gen_random_uuid(),
    owner_id uuid not null references auth.users(id) on delete cascade,
    medicine_name text not null constraint chk_medicine_reminders_name check (char_length(trim(medicine_name)) between 1 and 120),
    instructions text null constraint chk_medicine_reminders_instructions check (instructions is null or char_length(trim(instructions)) <= 300),
    reminder_date date not null,
    reminder_time time not null,
    timezone text not null constraint chk_medicine_reminders_timezone check (char_length(trim(timezone)) between 1 and 64),
    recurrence text not null constraint chk_medicine_reminders_recurrence check (recurrence in ('once', 'daily', 'weekly')),
    enabled boolean not null default true,
    confirmed_at timestamptz not null,
    version integer not null default 1 constraint chk_medicine_reminders_version check (version >= 1),
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now(),
    constraint uq_medicine_reminders_owner_id unique (owner_id, id)
);

create index idx_medicine_reminders_owner
    on public.medicine_reminders (owner_id);

create trigger trg_medicine_reminders_updated_at
    before update on public.medicine_reminders
    for each row
    execute function public.healthcare_set_updated_at();

create trigger trg_medicine_reminders_validate_tz
    before insert or update of timezone on public.medicine_reminders
    for each row
    execute function public.healthcare_validate_timezone();

alter table public.medicine_reminders enable row level security;

create policy "medicine_reminders_select_own"
    on public.medicine_reminders for select
    to authenticated
    using (auth.uid() = owner_id);

create policy "medicine_reminders_insert_own"
    on public.medicine_reminders for insert
    to authenticated
    with check (auth.uid() = owner_id);

create policy "medicine_reminders_update_own"
    on public.medicine_reminders for update
    to authenticated
    using (auth.uid() = owner_id)
    with check (auth.uid() = owner_id);

create policy "medicine_reminders_delete_own"
    on public.medicine_reminders for delete
    to authenticated
    using (auth.uid() = owner_id);

-- 3. Reminder Events (append-only; composite FK prevents cross-owner reminder references)
create table public.reminder_events (
    id uuid primary key default gen_random_uuid(),
    owner_id uuid not null references auth.users(id) on delete cascade,
    reminder_id uuid not null,
    action text not null constraint chk_reminder_events_action check (action in ('taken', 'snoozed', 'skipped')),
    recorded_at timestamptz not null default now(),
    constraint fk_reminder_events_owner_reminder
        foreign key (owner_id, reminder_id)
        references public.medicine_reminders(owner_id, id)
        on delete cascade
);

create index idx_reminder_events_owner_reminder
    on public.reminder_events (owner_id, reminder_id, recorded_at desc);

alter table public.reminder_events enable row level security;

create policy "reminder_events_select_own"
    on public.reminder_events for select
    to authenticated
    using (auth.uid() = owner_id);

create policy "reminder_events_insert_own"
    on public.reminder_events for insert
    to authenticated
    with check (auth.uid() = owner_id);

-- 4. Reminder Draft Confirmations (immutable tombstones per (owner_id, draft_id, version))
-- Primary key (owner_id, draft_id, version) allows newer draft versions without needing UPDATE/DELETE grants.
create table public.reminder_draft_confirmations (
    owner_id uuid not null references auth.users(id) on delete cascade,
    draft_id text not null constraint chk_draft_confirmations_draft_id check (char_length(trim(draft_id)) between 1 and 128),
    version integer not null constraint chk_draft_confirmations_version check (version >= 1),
    reminder_id uuid null,
    confirmed_at timestamptz not null default now(),
    primary key (owner_id, draft_id, version),
    constraint fk_draft_confirmations_owner_reminder
        foreign key (owner_id, reminder_id)
        references public.medicine_reminders(owner_id, id)
        on delete set null (reminder_id)
);

create index idx_draft_confirmations_owner_reminder
    on public.reminder_draft_confirmations (owner_id, reminder_id)
    where reminder_id is not null;

alter table public.reminder_draft_confirmations enable row level security;

create policy "reminder_draft_confirmations_select_own"
    on public.reminder_draft_confirmations for select
    to authenticated
    using (auth.uid() = owner_id);

-- Server-only atomic confirmation RPC.
-- Invoked exclusively by FastAPI using service_role AFTER FastAPI verifies the user's JWT
-- and validates the authoritative draft in ActionDraftStore.
-- EXECUTE is revoked from PUBLIC, anon, and authenticated so clients cannot invoke it directly.
create or replace function public.record_confirmed_ai_reminder(
    p_owner_id uuid,
    p_draft_id text,
    p_version integer,
    p_medicine_name text,
    p_reminder_time time,
    p_reminder_date date,
    p_timezone text,
    p_recurrence text,
    p_instructions text default null
)
returns table (
    confirmation_status text,
    reminder_id uuid,
    version integer,
    confirmed_at timestamptz
)
language plpgsql
security definer
set search_path = ''
as $$
declare
    v_now timestamptz := now();
    v_latest public.reminder_draft_confirmations%rowtype;
    v_prev_reminder_id uuid;
    v_reminder_id uuid;
    v_effective_date date;
begin
    if p_owner_id is null then
        raise exception 'UNAUTHORIZED' using errcode = '42501';
    end if;

    -- Serialize concurrent confirmations for the same (owner_id, draft_id) within this transaction
    perform pg_catalog.pg_advisory_xact_lock(
        pg_catalog.hashtextextended(p_owner_id::text || ':' || trim(p_draft_id), 0)
    );

    select *
    into v_latest
    from public.reminder_draft_confirmations rdc
    where rdc.owner_id = p_owner_id
      and rdc.draft_id = trim(p_draft_id)
    order by rdc.version desc
    limit 1;

    if found then
        if p_version < v_latest.version then
            raise exception 'STALE_DRAFT' using errcode = 'P0001';
        end if;

        if v_latest.reminder_id is null then
            -- Consumed reminder was deleted; block replay
            raise exception 'STALE_DRAFT' using errcode = 'P0001';
        end if;

        if p_version = v_latest.version then
            return query
            select 'already_confirmed'::text, v_latest.reminder_id, v_latest.version, v_latest.confirmed_at;
            return;
        end if;

        v_prev_reminder_id := v_latest.reminder_id;
    end if;

    v_effective_date := coalesce(p_reminder_date, (v_now at time zone trim(p_timezone))::date);

    if v_prev_reminder_id is not null then
        update public.medicine_reminders mr
        set medicine_name = trim(p_medicine_name),
            instructions = nullif(trim(coalesce(p_instructions, '')), ''),
            reminder_date = v_effective_date,
            reminder_time = p_reminder_time,
            timezone = trim(p_timezone),
            recurrence = p_recurrence,
            version = p_version,
            confirmed_at = v_now
        where mr.id = v_prev_reminder_id
          and mr.owner_id = p_owner_id;

        if not found then
            raise exception 'STALE_DRAFT' using errcode = 'P0001';
        end if;
        v_reminder_id := v_prev_reminder_id;
    else
        insert into public.medicine_reminders (
            owner_id,
            medicine_name,
            instructions,
            reminder_date,
            reminder_time,
            timezone,
            recurrence,
            enabled,
            confirmed_at,
            version
        )
        values (
            p_owner_id,
            trim(p_medicine_name),
            nullif(trim(coalesce(p_instructions, '')), ''),
            v_effective_date,
            p_reminder_time,
            trim(p_timezone),
            p_recurrence,
            true,
            v_now,
            p_version
        )
        returning id into v_reminder_id;
    end if;

    insert into public.reminder_draft_confirmations (
        owner_id,
        draft_id,
        version,
        reminder_id,
        confirmed_at
    )
    values (
        p_owner_id,
        trim(p_draft_id),
        p_version,
        v_reminder_id,
        v_now
    );

    return query
    select 'confirmed'::text, v_reminder_id, p_version, v_now;
end;
$$;

revoke all on function public.record_confirmed_ai_reminder(uuid, text, integer, text, time, date, text, text, text) from public, anon, authenticated;
grant execute on function public.record_confirmed_ai_reminder(uuid, text, integer, text, time, date, text, text, text) to service_role;

-- Explicit least-privilege table grants
revoke all on public.trusted_contacts, public.medicine_reminders, public.reminder_events, public.reminder_draft_confirmations from public, anon, authenticated;
grant select, insert, update, delete on public.trusted_contacts to authenticated;
grant select, insert, update, delete on public.medicine_reminders to authenticated;
grant select, insert on public.reminder_events to authenticated;
grant select on public.reminder_draft_confirmations to authenticated;

commit;
