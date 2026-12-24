-- Вход по почте и паролю. Почта хранится так же, как телефон:
--   email_sealed — зашифрована ключом из окружения;
--   email_index  — отпечаток HMAC: по нему ищем аккаунт при входе и не даём зарегистрировать
--                  один адрес дважды.
-- У аккаунтов, созданных до этой миграции, почты нет, и войти в них нельзя. Главному менеджеру
-- её задаёт запуск приложения из окружения (ChiefBootstrap); остальные такие аккаунты были только
-- вымышленными.
alter table users
    add column email_sealed text,
    add column email_index  bytea,
    add constraint users_email_index_key unique (email_index);

-- Телефон больше не логин. Участнику он по-прежнему обязателен (звонок менеджера, обмен
-- телефонами после двух согласий) — это проверяет приложение. Менеджеру телефон не нужен вовсе.
alter table users
    alter column phone_sealed drop not null,
    alter column phone_index drop not null;
-- У удалённого аккаунта телефон стирался в пустую строку со случайным отпечатком. Теперь «нет
-- телефона» — это просто пусто
update users set phone_sealed = null, phone_index = null where phone_sealed = '';
-- Телефон менеджера был только логином: больше он ни для чего не нужен
update users set phone_sealed = null, phone_index = null where role in ('MANAGER', 'CHIEF_MANAGER');

-- Второго шага входа через приложение с кодами у менеджера больше нет
alter table users
    drop column totp_sealed,
    drop column totp_confirmed;

-- Коды из писем: подтверждение почты при регистрации и смена забытого пароля.
-- Самих адресов и кодов в таблице нет: key — отпечаток «зачем код + адрес», code_hash — отпечаток
-- кода (оба — HMAC с ключом из окружения). Строка появляется и для адреса без аккаунта: иначе по
-- ответу «подождите» было бы видно, зарегистрирован адрес или нет.
create table email_codes
(
    key          bytea primary key,
    code_hash    bytea                    not null,
    -- Сколько раз код уже пробовали ввести
    attempts     int                      not null default 0,
    -- Сколько писем ушло на этот адрес с начала часа window_start
    sends        int                      not null default 1,
    window_start timestamp with time zone not null,
    sent_at      timestamp with time zone not null,
    expires_at   timestamp with time zone not null
);

create index email_codes_expiry_idx on email_codes (expires_at);

-- Забытый пароль раньше меняли по коду, который диктовал менеджер. Теперь код приходит письмом
drop table password_resets;

-- Сколько писем с кодом отправлено по этому приглашению и по этой ссылке родственника. Без счёта
-- одним приглашением можно было бы разослать письма на сколько угодно чужих адресов
alter table invites
    add column codes_sent int not null default 0;
alter table profiles
    add column claim_codes_sent int not null default 0;
