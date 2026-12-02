-- Security Advisor fix: restrict execution of Supabase's platform-provided
-- public.rls_auto_enable() event trigger function so public, anon, and authenticated
-- cannot invoke it directly, while preserving the ensure_rls event trigger and
-- automatic RLS behavior on newly created public tables.

do $$
begin
    if exists (
        select 1
        from pg_catalog.pg_proc p
        join pg_catalog.pg_namespace n on n.oid = p.pronamespace
        where n.nspname = 'public'
          and p.proname = 'rls_auto_enable'
          and pg_catalog.pg_get_function_identity_arguments(p.oid) = ''
          and p.prosecdef = true
    ) then
        revoke execute on function public.rls_auto_enable()
        from public, anon, authenticated;
    end if;
end;
$$;
