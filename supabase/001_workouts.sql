-- Samsung Health -> Health Connect -> Supabase sync
-- Tables live in a private "health" schema that the public API cannot reach.
-- The phone app only calls public.sync_health(), which checks the app's own
-- sync token (stored as a SHA-256 hash, first device to call registers it).

create schema if not exists health;
revoke all on schema health from public, anon, authenticated;

create table if not exists health.workouts (
  id              text primary key,          -- Health Connect record id
  exercise_type   int,
  exercise_name   text,
  title           text,
  notes           text,
  start_time      timestamptz not null,
  end_time        timestamptz not null,
  duration_min    numeric(7,1),
  active_kcal     numeric(8,1),
  total_kcal      numeric(8,1),
  distance_m      numeric(10,1),
  steps           bigint,
  avg_hr          numeric(5,1),
  min_hr          numeric(5,1),
  max_hr          numeric(5,1),
  source_app      text,
  last_modified   timestamptz,
  synced_at       timestamptz not null default now()
);
create index if not exists workouts_start_idx on health.workouts (start_time desc);

create table if not exists health.daily_activity (
  day             date primary key,          -- local date on the phone
  steps           bigint,
  active_kcal     numeric(8,1),
  total_kcal      numeric(8,1),
  distance_m      numeric(10,1),
  synced_at       timestamptz not null default now()
);

create table if not exists health.sync_device (
  token_hash      text primary key,
  created_at      timestamptz not null default now(),
  last_sync_at    timestamptz
);

alter table health.workouts       enable row level security;
alter table health.daily_activity enable row level security;
alter table health.sync_device    enable row level security;
-- No policies on purpose: nobody reads or writes these tables through the API.

create or replace function public.sync_health(p_token text, p_workouts jsonb, p_days jsonb)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_hash text;
  v_w int := 0;
  v_d int := 0;
begin
  if p_token is null or length(p_token) < 32 then
    raise exception 'invalid token';
  end if;
  v_hash := encode(extensions.digest(p_token, 'sha256'), 'hex');

  -- First device to sync registers its token; afterwards only that token works.
  if not exists (select 1 from health.sync_device) then
    insert into health.sync_device (token_hash) values (v_hash);
  elsif not exists (select 1 from health.sync_device where token_hash = v_hash) then
    raise exception 'unknown device';
  end if;

  insert into health.workouts as w (id, exercise_type, exercise_name, title, notes,
      start_time, end_time, duration_min, active_kcal, total_kcal, distance_m, steps,
      avg_hr, min_hr, max_hr, source_app, last_modified, synced_at)
  select r.id, r.exercise_type, r.exercise_name, r.title, r.notes,
      r.start_time, r.end_time, r.duration_min, r.active_kcal, r.total_kcal, r.distance_m, r.steps,
      r.avg_hr, r.min_hr, r.max_hr, r.source_app, r.last_modified, now()
  from jsonb_to_recordset(coalesce(p_workouts, '[]'::jsonb)) as r(
      id text, exercise_type int, exercise_name text, title text, notes text,
      start_time timestamptz, end_time timestamptz, duration_min numeric, active_kcal numeric,
      total_kcal numeric, distance_m numeric, steps bigint, avg_hr numeric, min_hr numeric,
      max_hr numeric, source_app text, last_modified timestamptz)
  on conflict (id) do update set
      exercise_type = excluded.exercise_type, exercise_name = excluded.exercise_name,
      title = excluded.title, notes = excluded.notes,
      start_time = excluded.start_time, end_time = excluded.end_time,
      duration_min = excluded.duration_min, active_kcal = excluded.active_kcal,
      total_kcal = excluded.total_kcal, distance_m = excluded.distance_m, steps = excluded.steps,
      avg_hr = excluded.avg_hr, min_hr = excluded.min_hr, max_hr = excluded.max_hr,
      source_app = excluded.source_app, last_modified = excluded.last_modified, synced_at = now();
  get diagnostics v_w = row_count;

  insert into health.daily_activity as d (day, steps, active_kcal, total_kcal, distance_m, synced_at)
  select r.day, r.steps, r.active_kcal, r.total_kcal, r.distance_m, now()
  from jsonb_to_recordset(coalesce(p_days, '[]'::jsonb)) as r(
      day date, steps bigint, active_kcal numeric, total_kcal numeric, distance_m numeric)
  on conflict (day) do update set
      steps = excluded.steps, active_kcal = excluded.active_kcal,
      total_kcal = excluded.total_kcal, distance_m = excluded.distance_m, synced_at = now();
  get diagnostics v_d = row_count;

  update health.sync_device set last_sync_at = now() where token_hash = v_hash;
  return jsonb_build_object('workouts', v_w, 'days', v_d);
end;
$$;

revoke all on function public.sync_health(text, jsonb, jsonb) from public, authenticated;
grant execute on function public.sync_health(text, jsonb, jsonb) to anon;
