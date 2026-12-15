-- ============================================================
--  SunnyHome · PUSH  ·  ejecutar en Supabase → SQL Editor
--  Antes de ejecutar, cambia  TU_SECRETO  (aparece 1 vez al final)
--  por una clave larga inventada por ti. La MISMA clave va en el
--  secreto PUSH_SECRET de la función (ver PUSH-SETUP.md).
-- ============================================================

create extension if not exists pg_net with schema extensions;

-- 1) Tokens de los celulares (solo accesible por el servidor y por la función de abajo)
create table if not exists public.push_tokens (
  token      text primary key,
  user_id    uuid not null,
  home_id    text not null,
  updated_at timestamptz not null default now()
);
alter table public.push_tokens enable row level security;  -- sin políticas: nadie la lee desde la app

-- 2) La app registra su token con esta función (verifica que seas miembro de la casa)
create or replace function public.register_push_token(p_token text, p_home text)
returns void language plpgsql security definer set search_path = public as $$
begin
  if auth.uid() is null then raise exception 'no auth'; end if;
  if not exists (select 1 from public.members where user_id = auth.uid() and home_id::text = p_home) then
    raise exception 'not a member';
  end if;
  insert into public.push_tokens (token, user_id, home_id, updated_at)
  values (p_token, auth.uid(), p_home, now())
  on conflict (token) do update set user_id = auth.uid(), home_id = p_home, updated_at = now();
end $$;
grant execute on function public.register_push_token(text, text) to authenticated;

-- 3) Cada vez que se inserta algo, avisar a la función "push"
create or replace function public.push_notify()
returns trigger language plpgsql security definer set search_path = public, extensions as $$
begin
  perform net.http_post(
    url     := 'https://ueqyhmgzqqyemejpbbvi.supabase.co/functions/v1/push',
    headers := jsonb_build_object('Content-Type', 'application/json', 'x-push-secret', 'solecitosolecitosolecitosolecitosolecito'),
    body    := jsonb_build_object('type', 'row', 'table', TG_TABLE_NAME, 'record', to_jsonb(NEW))
  );
  return NEW;
end $$;

drop trigger if exists push_messages on public.messages;
create trigger push_messages after insert on public.messages for each row execute function public.push_notify();
drop trigger if exists push_notes on public.notes;
create trigger push_notes    after insert on public.notes    for each row execute function public.push_notify();
drop trigger if exists push_photos on public.photos;
create trigger push_photos   after insert on public.photos   for each row execute function public.push_notify();
drop trigger if exists push_answers on public.answers;
create trigger push_answers  after insert on public.answers  for each row execute function public.push_notify();
