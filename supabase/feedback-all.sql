create extension if not exists pgcrypto;

create table if not exists public.feedback (
  id uuid primary key default gen_random_uuid(),
  created_at timestamptz not null default now(),
  category text not null check (category in ('bug', 'suggestion')),
  message text not null check (char_length(btrim(message)) between 1 and 4000),
  app_version text,
  platform text
);

alter table public.feedback enable row level security;

revoke all on table public.feedback from public, anon, authenticated;
grant insert on table public.feedback to anon;

drop policy if exists "feedback_anon_insert" on public.feedback;
create policy "feedback_anon_insert"
  on public.feedback
  for insert
  to anon
  with check (
    category in ('bug', 'suggestion')
    and char_length(btrim(message)) between 1 and 4000
  );

create table if not exists public.feedback_read_config (
  id integer primary key default 1 check (id = 1),
  secret text not null
);

insert into public.feedback_read_config (id, secret)
values (1, 'REMPLACER_PAR_UN_SECRET_LONG')
on conflict (id) do nothing;

alter table public.feedback_read_config enable row level security;
revoke all on table public.feedback_read_config from public, anon, authenticated;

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

revoke all on function public.feedback_read(text, timestamptz, integer) from public, anon, authenticated;
grant execute on function public.feedback_read(text, timestamptz, integer) to anon;
