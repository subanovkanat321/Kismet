-- Удалённый аккаунт. Строка остаётся (на её номер ссылаются журнал и коды приглашения),
-- но телефона и пароля в ней больше нет: phone_sealed пуст, phone_index заменён случайным.
alter table users drop constraint users_status_check;
alter table users add constraint users_status_check check (status in ('ACTIVE', 'BLOCKED', 'DELETED'));
