-- Блокировки, жалобы и «этих двоих друг другу не предлагать» привязаны к аккаунту, а не к номеру
-- анкеты: раньше человек удалял анкету, заводил новую — и всё это переставало действовать.

-- Кого друг другу больше не предлагать после удаления анкеты: тех, кто отказал или кому отказали,
-- и тех, с кем была пара. Строка пишется, когда одна из двух анкет удаляется.
create table avoidances
(
    user_id       bigint                   not null,
    other_user_id bigint                   not null,
    created_at    timestamp with time zone not null,
    primary key (user_id, other_user_id)
);

create index avoidances_other_idx on avoidances (other_user_id);

alter table blocks
    add column blocker_user_id bigint,
    add column blocked_user_id bigint;

update blocks b
set blocker_user_id = (select owner_user_id from profiles p where p.id = b.blocker_profile_id),
    blocked_user_id = (select owner_user_id from profiles p where p.id = b.blocked_profile_id);

-- Блокировки анкет, которых уже нет: восстановить аккаунт по ним нельзя
delete
from blocks
where blocker_user_id is null
   or blocked_user_id is null;

alter table blocks
    drop constraint blocks_pkey;
drop index blocks_blocked_idx;
alter table blocks
    drop column blocker_profile_id,
    drop column blocked_profile_id,
    alter column blocker_user_id set not null,
    alter column blocked_user_id set not null,
    add primary key (blocker_user_id, blocked_user_id);

create index blocks_blocked_idx on blocks (blocked_user_id);

-- У старых жалоб на уже удалённые анкеты аккаунт остаётся пустым
alter table reports
    add column reporter_user_id bigint,
    add column target_user_id   bigint;

update reports r
set reporter_user_id = (select owner_user_id from profiles p where p.id = r.reporter_profile_id),
    target_user_id   = (select owner_user_id from profiles p where p.id = r.target_profile_id);

-- Одна открытая жалоба одного человека на другого: двойное нажатие кнопки не создаст вторую
create unique index reports_open_pair_idx on reports (reporter_user_id, target_user_id) where status = 'OPEN';
