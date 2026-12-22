-- Аккаунты. Телефон хранится дважды:
--   phone_sealed — зашифрован ключом из окружения (прочитать можно только с ключом);
--   phone_index  — отпечаток HMAC с другим ключом: по нему ищем аккаунт при входе
--                  и не даём зарегистрировать номер дважды. Без ключа номер по нему не подобрать.
create table users
(
    id                   bigint generated always as identity primary key,
    role                 text                     not null check (role in ('PARTICIPANT', 'REPRESENTATIVE', 'MANAGER', 'CHIEF_MANAGER')),
    phone_sealed         text                     not null,
    phone_index          bytea                    not null unique,
    password_hash        text                     not null,
    -- Вошёл по одноразовому коду от менеджера — обязан задать свой пароль
    must_change_password boolean                  not null default false,
    -- Только у менеджера: анкеты какого пола он ведёт
    manages_sex          text check (manages_sex in ('MALE', 'FEMALE')),
    -- Второй шаг входа менеджера: секрет приложения с кодами, зашифрован
    totp_sealed          text,
    totp_confirmed       boolean                  not null default false,
    status               text                     not null default 'ACTIVE' check (status in ('ACTIVE', 'BLOCKED')),
    failed_logins        int                      not null default 0,
    locked_until         timestamp with time zone,
    created_at           timestamp with time zone not null
);

-- Коды приглашения: регистрация только по коду, код одноразовый
create table invites
(
    code       text primary key,
    created_by bigint                   not null references users (id),
    created_at timestamp with time zone not null,
    expires_at timestamp with time zone not null,
    used_by    bigint references users (id),
    used_at    timestamp with time zone
);

create index invites_created_by_idx on invites (created_by, created_at);
