-- Not used: Sonora syncs over your own Wi-Fi. Kept with Cloud.kt in case that ever changes.
-- Run once in the Supabase SQL editor. Every user can reach only their own rows.
create sequence if not exists public.entry_seq;
create table if not exists public.entry (
  user_id uuid not null default auth.uid() references auth.users (id) on delete cascade,
  id text not null check (length(id) between 3 and 200),
  data jsonb check (data is null or pg_column_size(data) < 8000),
  at bigint not null check (at > 0),
  seq bigint not null default nextval('public.entry_seq'),
  primary key (user_id, id)
);
create index if not exists entry_by_seq on public.entry (user_id, seq);
alter table public.entry enable row level security;
revoke all on public.entry from anon, authenticated;
grant select, insert, update on public.entry to authenticated;
grant usage on sequence public.entry_seq to authenticated;
drop policy if exists own_read on public.entry;
drop policy if exists own_insert on public.entry;
drop policy if exists own_update on public.entry;
create policy own_read on public.entry for select to authenticated using (user_id = (select auth.uid()));
create policy own_insert on public.entry for insert to authenticated with check (user_id = (select auth.uid()));
create policy own_update on public.entry for update to authenticated using (user_id = (select auth.uid())) with check (user_id = (select auth.uid()));

-- Stores each change only if it is newer than what is there, and answers with what is stored now.
create or replace function public.push(entries jsonb)
returns table (id text, data jsonb, at bigint)
language plpgsql security invoker set search_path = '' as $$
#variable_conflict use_column
declare
  me uuid := auth.uid();
  now_ms bigint := (extract(epoch from clock_timestamp()) * 1000)::bigint;
begin
  if me is null then raise exception 'not signed in'; end if;
  if jsonb_typeof(entries) <> 'array' or jsonb_array_length(entries) > 500 then raise exception 'bad batch'; end if;
  -- One writer per user at a time, so a reader can never skip a lower seq that commits late.
  perform pg_advisory_xact_lock(hashtextextended(me::text, 0));
  insert into public.entry as e (user_id, id, data, at)
  select distinct on (x->>'id') me, x->>'id', nullif(x->'data', 'null'::jsonb), least((x->>'at')::bigint, now_ms)
  from jsonb_array_elements(entries) x order by x->>'id', (x->>'at')::bigint desc
  on conflict (user_id, id) do update set data = excluded.data, at = excluded.at, seq = nextval('public.entry_seq')
  where excluded.at > e.at;
  return query select e.id, e.data, e.at from public.entry e
  where e.user_id = me and e.id in (select x->>'id' from jsonb_array_elements(entries) x);
end $$;
revoke all on function public.push(jsonb) from public, anon;
grant execute on function public.push(jsonb) to authenticated;

do $$ begin
  if exists (select 1 from pg_publication where pubname = 'supabase_realtime')
     and not exists (select 1 from pg_publication_tables where pubname = 'supabase_realtime' and schemaname = 'public' and tablename = 'entry')
  then alter publication supabase_realtime add table public.entry; end if;
end $$;
