-- Заявка на приглашение. Человек без кода оставляет имя и телефон; менеджер того же пола
-- перезванивает и либо выдаёт код приглашения, либо отклоняет заявку.
--
-- Имя и телефон зашифрованы ключом из окружения. Сколько они хранятся:
--   у отклонённой заявки стираются сразу;
--   заявка с выданным кодом удаляется целиком, когда человек по этому коду зарегистрировался;
--   любая заявка удаляется целиком через 30 дней после подачи.
create table invite_requests
(
    id           bigint generated always as identity primary key,
    sex          text                     not null check (sex in ('MALE', 'FEMALE')),
    name_sealed  text,
    phone_sealed text,
    -- Отпечаток телефона (HMAC с ключом из окружения): по нему с одного номера не бывает двух
    -- открытых заявок. Считается иначе, чем отпечаток телефона аккаунта, — по двум таблицам
    -- нельзя сопоставить, кто из подавших заявку уже зарегистрирован
    phone_index  bytea,
    status       text                     not null default 'NEW' check (status in ('NEW', 'INVITED', 'DECLINED')),
    created_at   timestamp with time zone not null,
    handled_by   bigint references users (id),
    handled_at   timestamp with time zone,
    -- Код, выданный по этой заявке
    invite_code  text references invites (code)
);

create unique index invite_requests_open_phone_idx on invite_requests (phone_index) where status = 'NEW';
create index invite_requests_queue_idx on invite_requests (status, sex, created_at);
create index invite_requests_invite_idx on invite_requests (invite_code) where invite_code is not null;
