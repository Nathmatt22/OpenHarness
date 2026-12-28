-- OpenHarness — read-only access to `feedback` for an external agent (Buffy).
-- Run this in the SQL Editor of the SAME Supabase project as supabase/feedback.sql.
-- This file is NOT used by the app. Keep the secret out of the app and the repo.

-- 1) Secret storage: one row, never readable with the anon key.
create table if not exists public.feedback_read_config (
  id integer primary key default 1 check (id = 1),
  secret text not null
);

-- CHANGE THIS VALUE. Put a long random string (at least 32 characters,
-- e.g. `openssl rand -hex 32`) instead of the placeholder, and give it to Buffy.
insert into public.feedback_read_config (id, secret)
values (1, 'REMPLACER_PAR_UN_SECRET_LONG')
on conflict (id) do nothing;

alter table public.feedback_read_config enable row level security;
revoke all on table public.feedback_read_config from public, anon, authenticated;

-- 2) RPC readable with the anon key. SECURITY DEFINER lets it read
--    public.feedback (which stays INSERT-only for anon) after the secret check.
--    Returns rows oldest first, at most 100.
create or replace function public.feedback_read(
  p_secret text,
  p_since timestamptz default null,
  p_limit integer default 100
)
returns table (
  id uuid,
  created_at timestamptz,
  category text,
  message text,
  app_version text,
  platform text
)
language plpgsql
security definer
set search_path = public
as $$
declare
  expected text;
  lim integer;
begin
  select c.secret into expected from public.feedback_read_config c where c.id = 1;
  if expected is null or expected = '' or p_secret is null or p_secret = '' or p_secret <> expected then
    raise exception 'unauthorized' using errcode = '28000';
  end if;
  lim := least(greatest(coalesce(p_limit, 100), 1), 100);
  return query
    select f.id, f.created_at, f.category, f.message, f.app_version, f.platform
    from public.feedback f
    where p_since is null or f.created_at > p_since
    order by f.created_at asc
    limit lim;
end;
$$;

-- 3) Only anon (the app key) can call the RPC; the secret protects access.
revoke all on function public.feedback_read(text, timestamptz, integer) from public, anon, authenticated;
grant execute on function public.feedback_read(text, timestamptz, integer) to anon;

-- The RLS on public.feedback is unchanged: anon = INSERT only, no public read.
