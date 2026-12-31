-- Food widget: today's totals for the home screen widget, and a queue for foods
-- typed on the phone. Claude turns queued text into food_log rows later.
-- Tables stay closed; the phone only calls the token-checked functions below.

create table if not exists health.targets (
  id          bigserial primary key,
  day         date,                       -- null = the default target
  kcal        int not null,
  protein_g   int not null,
  carbs_g     int not null,
  fat_g       int not null,
  note        text,
  updated_at  timestamptz not null default now()
);
create unique index if not exists targets_day_uidx on health.targets (coalesce(day, '1900-01-01'::date));
alter table health.targets enable row level security;

insert into health.targets (day, kcal, protein_g, carbs_g, fat_g, note)
select null, 1850, 150, 190, 55, 'Default daily target (Dec 30)'
where not exists (select 1 from health.targets where day is null);

create table if not exists health.food_queue (
  id            bigserial primary key,
  created_at    timestamptz not null default now(),
  day           date not null,             -- local date on the phone
  entered_at    timestamptz not null,      -- when he typed it
  meal          text,                      -- breakfast/lunch/dinner/snack guess from the phone, may be null
  text          text not null,
  status        text not null default 'pending' check (status in ('pending','processed','failed','cancelled')),
  processed_at  timestamptz,
  food_log_ids  bigint[],
  note          text                       -- Claude's note, e.g. why it failed
);
create index if not exists food_queue_pending_idx on health.food_queue (status, created_at);
alter table health.food_queue enable row level security;

-- Raises unless the token belongs to a device registered by sync_health.
create or replace function health.require_device(p_token text)
returns void language plpgsql security definer set search_path = '' as $$
begin
  if p_token is null or length(p_token) < 32 or not exists (
    select 1 from health.sync_device
    where token_hash = encode(extensions.digest(p_token, 'sha256'), 'hex')
  ) then
    raise exception 'unknown device';
  end if;
end;
$$;
revoke all on function health.require_device(text) from public, anon, authenticated;

create or replace function public.health_today(p_token text, p_day date)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  v_target health.targets;
begin
  perform health.require_device(p_token);
  select * into v_target from health.targets
    where day = p_day or day is null order by day nulls last limit 1;
  return jsonb_build_object(
    'day', p_day,
    'target', jsonb_build_object('kcal', v_target.kcal, 'protein_g', v_target.protein_g,
                                 'carbs_g', v_target.carbs_g, 'fat_g', v_target.fat_g, 'note', v_target.note),
    'totals', (select jsonb_build_object(
                  'kcal', coalesce(round(sum(kcal)), 0), 'protein_g', coalesce(round(sum(protein_g)), 0),
                  'carbs_g', coalesce(round(sum(carbs_g)), 0), 'fat_g', coalesce(round(sum(fat_g)), 0),
                  'items', count(*))
               from health.food_log where day = p_day),
    'items', coalesce((select jsonb_agg(jsonb_build_object('food', food, 'meal', meal,
                         'kcal', round(kcal), 'eaten_at', eaten_at) order by eaten_at desc, id desc)
               from health.food_log where day = p_day), '[]'::jsonb),
    'pending', coalesce((select jsonb_agg(jsonb_build_object('id', id, 'text', text, 'entered_at', entered_at)
                         order by entered_at desc)
               from health.food_queue where day = p_day and status = 'pending'), '[]'::jsonb)
  );
end;
$$;

create or replace function public.health_queue_food(p_token text, p_day date, p_text text,
                                                    p_entered_at timestamptz, p_meal text default null)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  v_id bigint;
begin
  perform health.require_device(p_token);
  if p_text is null or length(btrim(p_text)) = 0 then raise exception 'empty entry'; end if;
  if length(p_text) > 500 then raise exception 'entry too long'; end if;
  if p_meal is not null and p_meal not in ('breakfast','lunch','dinner','snack') then p_meal := null; end if;
  insert into health.food_queue (day, entered_at, meal, text)
    values (p_day, coalesce(p_entered_at, now()), p_meal, btrim(p_text))
    returning id into v_id;
  return jsonb_build_object('id', v_id);
end;
$$;

create or replace function public.health_cancel_queued(p_token text, p_id bigint)
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  v_n int;
begin
  perform health.require_device(p_token);
  update health.food_queue set status = 'cancelled', processed_at = now()
    where id = p_id and status = 'pending';
  get diagnostics v_n = row_count;
  return jsonb_build_object('cancelled', v_n);
end;
$$;

revoke all on function public.health_today(text, date) from public, authenticated;
revoke all on function public.health_queue_food(text, date, text, timestamptz, text) from public, authenticated;
revoke all on function public.health_cancel_queued(text, bigint) from public, authenticated;
grant execute on function public.health_today(text, date) to anon;
grant execute on function public.health_queue_food(text, date, text, timestamptz, text) to anon;
grant execute on function public.health_cancel_queued(text, bigint) to anon;
