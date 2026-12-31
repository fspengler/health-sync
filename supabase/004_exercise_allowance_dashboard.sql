-- Exercise allowance and dashboard data.
-- Rule: on days without a manual row in health.targets, the target is the default
-- plus half the calories burned in that day's workouts, rounded to 10 kcal and capped
-- at 400 kcal. Workout calories are the workout's total burn minus resting burn for its
-- duration (latest BMR from Health Connect, or 1,644 kcal/day). The extra goes about
-- 3/4 to carbs and 1/4 to fat. A manual row for a day wins and gets no automatic extra.

create or replace function health.workout_kcal(p_total numeric, p_active numeric, p_minutes numeric, p_bmr numeric)
returns numeric language sql immutable set search_path = '' as $$
  select greatest(coalesce(p_total - coalesce(p_minutes, 0) * p_bmr / 1440.0, p_active, 0), 0)
$$;

create or replace function health.latest_bmr()
returns numeric language sql stable security definer set search_path = '' as $$
  select coalesce((select (data->>'kcal_per_day')::numeric from health.records
                   where type = 'basal_metabolic_rate' order by start_time desc limit 1), 1644)
$$;

create or replace function health.day_target(p_day date, p_tz text)
returns jsonb language plpgsql stable security definer set search_path = '' as $$
declare
  v_manual health.targets;
  v_default health.targets;
  v_bmr numeric := health.latest_bmr();
  v_ex numeric;
  v_allow int := 0;
begin
  select coalesce(round(sum(health.workout_kcal(total_kcal, active_kcal, duration_min, v_bmr))), 0) into v_ex
    from health.workouts where (start_time at time zone p_tz)::date = p_day;
  select * into v_manual from health.targets where day = p_day;
  if found then
    return jsonb_build_object('kcal', v_manual.kcal, 'protein_g', v_manual.protein_g, 'carbs_g', v_manual.carbs_g,
      'fat_g', v_manual.fat_g, 'base_kcal', v_manual.kcal, 'exercise_kcal', v_ex, 'allowance', 0,
      'manual', true, 'note', v_manual.note);
  end if;
  select * into v_default from health.targets where day is null;
  v_allow := least(400, (round(v_ex * 0.5 / 10) * 10)::int);
  return jsonb_build_object(
    'kcal', v_default.kcal + v_allow,
    'protein_g', v_default.protein_g,
    'carbs_g', v_default.carbs_g + round(v_allow * 0.75 / 4)::int,
    'fat_g', v_default.fat_g + round(v_allow * 0.25 / 9)::int,
    'base_kcal', v_default.kcal, 'exercise_kcal', v_ex, 'allowance', v_allow,
    'manual', false, 'note', v_default.note);
end;
$$;
revoke all on function health.day_target(date, text) from public, anon, authenticated;
revoke all on function health.latest_bmr() from public, anon, authenticated;

drop function if exists public.health_today(text, date);
create or replace function public.health_today(p_token text, p_day date, p_tz text default 'America/Campo_Grande')
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  v_bmr numeric := health.latest_bmr();
begin
  perform health.require_device(p_token);
  return jsonb_build_object(
    'day', p_day,
    'target', health.day_target(p_day, p_tz),
    'totals', (select jsonb_build_object(
                  'kcal', coalesce(round(sum(kcal)), 0), 'protein_g', coalesce(round(sum(protein_g)), 0),
                  'carbs_g', coalesce(round(sum(carbs_g)), 0), 'fat_g', coalesce(round(sum(fat_g)), 0),
                  'items', count(*))
               from health.food_log where day = p_day),
    'items', coalesce((select jsonb_agg(jsonb_build_object('food', food, 'meal', meal,
                         'kcal', round(kcal), 'protein_g', round(protein_g), 'eaten_at', eaten_at)
                         order by eaten_at desc, id desc)
               from health.food_log where day = p_day), '[]'::jsonb),
    'pending', coalesce((select jsonb_agg(jsonb_build_object('id', id, 'text', text, 'meal', meal, 'entered_at', entered_at)
                         order by entered_at desc)
               from health.food_queue where day = p_day and status = 'pending'), '[]'::jsonb),
    'workouts', coalesce((select jsonb_agg(jsonb_build_object('name', exercise_name, 'start', start_time,
                         'duration_min', round(duration_min), 'kcal', round(health.workout_kcal(total_kcal, active_kcal, duration_min, v_bmr)),
                         'avg_hr', round(avg_hr), 'distance_m', round(distance_m)) order by start_time)
               from health.workouts where (start_time at time zone p_tz)::date = p_day), '[]'::jsonb)
  );
end;
$$;

create or replace function public.health_dashboard(p_token text, p_today date, p_days int default 14,
                                                   p_tz text default 'America/Campo_Grande')
returns jsonb language plpgsql security definer set search_path = '' as $$
declare
  v_days int := least(greatest(coalesce(p_days, 14), 1), 90);
  v_from date := p_today - (v_days - 1);
  v_bmr numeric := health.latest_bmr();
begin
  perform health.require_device(p_token);
  return jsonb_build_object(
    'from', v_from, 'to', p_today,
    'days', (select jsonb_agg(jsonb_build_object(
                'day', d.day,
                'eaten_kcal', coalesce(f.kcal, 0), 'protein_g', coalesce(f.protein_g, 0),
                'carbs_g', coalesce(f.carbs_g, 0), 'fat_g', coalesce(f.fat_g, 0), 'food_items', coalesce(f.items, 0),
                'target', health.day_target(d.day, p_tz),
                'active_kcal', round(a.active_kcal), 'total_burn', round(a.total_kcal), 'steps', a.steps)
              order by d.day)
             from (select generate_series(v_from, p_today, interval '1 day')::date as day) d
             left join health.food_log_daily f on f.day = d.day
             left join health.daily_activity a on a.day = d.day),
    'workouts', coalesce((select jsonb_agg(jsonb_build_object(
                'day', (start_time at time zone p_tz)::date, 'start', start_time, 'name', exercise_name,
                'duration_min', round(duration_min), 'kcal', round(health.workout_kcal(total_kcal, active_kcal, duration_min, v_bmr)),
                'avg_hr', round(avg_hr), 'distance_m', round(distance_m)) order by start_time desc)
             from health.workouts where (start_time at time zone p_tz)::date between v_from and p_today), '[]'::jsonb),
    'weight', coalesce((select jsonb_agg(jsonb_build_object('day', day, 'kg', kg) order by day)
             from (select distinct on ((start_time at time zone p_tz)::date)
                          (start_time at time zone p_tz)::date as day, round((data->>'weight_kg')::numeric, 1) as kg
                   from health.records where type = 'weight' and start_time >= (p_today - 180)::timestamptz
                   order by (start_time at time zone p_tz)::date, start_time desc) w), '[]'::jsonb),
    'body_fat', coalesce((select jsonb_agg(jsonb_build_object('day', day, 'pct', pct) order by day)
             from (select distinct on ((start_time at time zone p_tz)::date)
                          (start_time at time zone p_tz)::date as day, round((data->>'body_fat_percent')::numeric, 1) as pct
                   from health.records where type = 'body_fat' and start_time >= (p_today - 180)::timestamptz
                   order by (start_time at time zone p_tz)::date, start_time desc) b), '[]'::jsonb)
  );
end;
$$;

revoke all on function public.health_today(text, date, text) from public, authenticated;
revoke all on function public.health_dashboard(text, date, int, text) from public, authenticated;
grant execute on function public.health_today(text, date, text) to anon;
grant execute on function public.health_dashboard(text, date, int, text) to anon;
