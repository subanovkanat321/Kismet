-- Журнал действий: кто что открыл и изменил. Только добавление: изменить или удалить запись
-- не может никто, включая главного менеджера, — это запрещает сама база.
-- В журнале только номера (кто, над чем) и код действия. Имён, телефонов и ответов здесь нет,
-- поэтому при удалении анкеты журнал остаётся как есть.
create table audit_log
(
    id           bigint generated always as identity primary key,
    at           timestamp with time zone not null,
    actor_id     bigint,
    action       text                     not null,
    subject_type text,
    subject_id   bigint,
    details      jsonb
);

create index audit_log_subject_idx on audit_log (subject_type, subject_id);
create index audit_log_actor_idx on audit_log (actor_id, at);

create function audit_log_is_append_only() returns trigger
    language plpgsql as
$$
begin
    raise exception 'audit_log: записи нельзя менять и удалять';
end
$$;

create trigger audit_log_no_change
    before update or delete
    on audit_log
    for each row
execute function audit_log_is_append_only();

create trigger audit_log_no_truncate
    before truncate
    on audit_log
    for each statement
execute function audit_log_is_append_only();
