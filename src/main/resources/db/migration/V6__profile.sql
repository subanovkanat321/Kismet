-- Анкета. Номер анкеты (id) — то, что видят другие люди вместо имени («№128»).
-- Поля, по которым работает жёсткий фильтр подбора, лежат отдельными колонками.
-- Зашифрованы (ключом из окружения): ответ о здоровье, требование к религиозности супруга,
-- телефон человека в анкете, начатой родственником.
create table profiles
(
    id                            bigint generated always as identity (start with 101) primary key,
    -- Чья анкета. Пусто, пока человек не принял анкету, начатую родственником
    owner_user_id                 bigint unique,
    -- Родственник (өкүл), который начал анкету
    representative_user_id        bigint,
    status                        text                     not null default 'DRAFT'
        check (status in ('DRAFT', 'SUBMITTED', 'APPROVED', 'RETURNED')),
    return_reason                 text,
    -- Временно скрыта самим человеком: в подборе не участвует
    hidden                        boolean                  not null default false,
    created_at                    timestamp with time zone not null,
    submitted_at                  timestamp with time zone,
    approved_at                   timestamp with time zone,

    -- Анкета родственника: телефон человека (зашифрован + отпечаток), ссылка-приглашение
    owner_phone_sealed            text,
    owner_phone_index             bytea unique,
    claim_token_hash              bytea unique,
    -- Не принял до этого срока — анкета удаляется целиком
    claim_expires_at              timestamp with time zone,

    name                          text,
    sex                           text check (sex in ('MALE', 'FEMALE')),
    birth_date                    date,
    height_cm                     int,
    weight_kg                     int,
    region                        text,
    district                      text,
    birth_region                  text,
    education                     text,
    school                        text,
    work_field                    text,
    occupation                    text,
    languages                     text[],
    marital_status                text,
    children                      text,
    ready_to_marry                text,
    future_living                 text,
    top_values                    text[],
    own_means                     text,
    partner_means                 text,
    partner_age_from              int,
    partner_age_to                int,
    partner_marital               text[],
    partner_with_children         boolean,
    partner_religion_sealed       text,
    partner_regions               text[],
    about                         text,
    health_sealed                 text,
    check (owner_user_id is not null or representative_user_id is not null)
);

create index profiles_representative_idx on profiles (representative_user_id);
create index profiles_claim_expiry_idx on profiles (claim_expires_at) where owner_user_id is null;
-- Очередь менеджера и подбор
create index profiles_status_sex_idx on profiles (status, sex);
