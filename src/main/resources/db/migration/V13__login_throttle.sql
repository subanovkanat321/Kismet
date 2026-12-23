-- Счётчик неудачных входов. Ключ — отпечаток (HMAC с ключом из окружения) телефона или
-- «знакомого браузера» этого аккаунта; самих номеров в таблице нет.
-- Строка появляется и для номера без аккаунта: иначе по задержке после пяти ошибок было бы видно,
-- зарегистрирован номер или нет.
create table login_throttle
(
    key          bytea primary key,
    failed       int                      not null,
    locked_until timestamp with time zone,
    updated_at   timestamp with time zone not null
);

create index login_throttle_updated_idx on login_throttle (updated_at);

-- Прежний счётчик жил в строке аккаунта: посторонний мог пятью ошибками закрыть вход хозяину
alter table users
    drop column failed_logins,
    drop column locked_until;

-- Сколько раз по этому коду пытались зарегистрировать уже занятый номер. После пяти раз код
-- перестаёт работать: по одному коду нельзя проверить, какие номера есть на сайте.
alter table invites
    add column failed_attempts int not null default 0;
