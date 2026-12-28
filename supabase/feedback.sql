-- OpenHarness — feedback table.
-- Run this in the SQL Editor of a NEW Supabase project.

create extension if not exists pgcrypto;

create table if not exists public.feedback (
  id uuid primary key default gen_random_uuid(),
  created_at timestamptz not null default now(),
  category text not null check (category in ('bug', 'suggestion')),
  message text not null check (char_length(btrim(message)) between 1 and 4000),
  app_version text,
  platform text
);

-- Row Level Security: the anon key ships inside the app, so it must be
-- able to INSERT only. Nobody can read, update or delete rows with it.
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
