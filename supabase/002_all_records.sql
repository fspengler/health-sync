-- Every other Health Connect record type (weight, body fat, sleep, heart rate, ...).
-- Same rules as 001: private "health" schema, row level security with no policies,
-- and one function the paired phone calls with its own token.

create table if not exists health.records (
  type            text not null,             -- e.g. weight, body_fat, sleep_session
  id              text not null,             -- Health Connect record id
  start_time      timestamptz not null,      -- time of the reading, or start of the interval
  end_time        timestamptz,               -- null for single readings
  data            jsonb not null,            -- values, with the unit in the key (weight_kg, ...)
  source_app      text,
  last_modified   timestamptz,
  synced_at       timestamptz not null default now(),
  primary key (type, id)
);
create index if not exists records_type_start_idx on health.records (type, start_time desc);

-- High-volume types, one row per type, local day and source app.
-- heart_rate, speed, power, cadence: points are [epoch_seconds, value]
-- steps, distance, calories, floors, ...: points are [start_epoch, end_epoch, value]
create table if not exists health.daily_series (
  type            text not null,
  day             date not null,             -- local date on the phone
  source_app      text not null,
  unit            text,
  points          jsonb not null,
  synced_at       timestamptz not null default now(),
  primary key (type, day, source_app)
);

alter table health.records      enable row level security;
alter table health.daily_series enable row level security;
-- No policies on purpose: nobody reads or writes these tables through the API.

create or replace function public.sync_health_records(p_token text, p_records jsonb, p_series jsonb)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  v_hash text;
  v_r int := 0;
  v_s int := 0;
begin
  if p_token is null or length(p_token) < 32 then
    raise exception 'invalid token';
  end if;
  v_hash := encode(extensions.digest(p_token, 'sha256'), 'hex');

  -- Only a phone already paired through sync_health may write.
  if not exists (select 1 from health.sync_device where token_hash = v_hash) then
    raise exception 'unknown device';
  end if;

  insert into health.records as t (type, id, start_time, end_time, data, source_app, last_modified, synced_at)
  select r.type, r.id, r.start_time, r.end_time, r.data, r.source_app, r.last_modified, now()
  from jsonb_to_recordset(coalesce(p_records, '[]'::jsonb)) as r(
      type text, id text, start_time timestamptz, end_time timestamptz, data jsonb,
      source_app text, last_modified timestamptz)
  on conflict (type, id) do update set
      start_time = excluded.start_time, end_time = excluded.end_time, data = excluded.data,
      source_app = excluded.source_app, last_modified = excluded.last_modified, synced_at = now();
  get diagnostics v_r = row_count;

  insert into health.daily_series as t (type, day, source_app, unit, points, synced_at)
  select r.type, r.day, r.source_app, r.unit, r.points, now()
  from jsonb_to_recordset(coalesce(p_series, '[]'::jsonb)) as r(
      type text, day date, source_app text, unit text, points jsonb)
  on conflict (type, day, source_app) do update set
      unit = excluded.unit, points = excluded.points, synced_at = now();
  get diagnostics v_s = row_count;

  update health.sync_device set last_sync_at = now() where token_hash = v_hash;
  return jsonb_build_object('records', v_r, 'series', v_s);
end;
$$;

revoke all on function public.sync_health_records(text, jsonb, jsonb) from public, authenticated;
grant execute on function public.sync_health_records(text, jsonb, jsonb) to anon;
