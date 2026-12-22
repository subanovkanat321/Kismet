-- Журнал событий Spring Modulith. Событие (например, «интерес стал взаимным») записывается
-- сюда в той же транзакции, что и само изменение. Обработчик отмечает запись выполненной.
-- Упало приложение — запись осталась невыполненной, и событие доставят повторно.
--
-- Схема — копия schema-postgresql.sql (v2) из spring-modulith-events-jdbc 2.1.1.
-- Создаём её миграцией: схемой управляет только Flyway.
-- При обновлении Spring Modulith сверять схему с новой версией.
create table event_publication
(
    id                     uuid                     not null,
    listener_id            text                     not null,
    event_type             text                     not null,
    serialized_event       text                     not null,
    publication_date       timestamp with time zone not null,
    completion_date        timestamp with time zone,
    status                 text,
    completion_attempts    int,
    last_resubmission_date timestamp with time zone,
    primary key (id)
);

create index event_publication_serialized_event_hash_idx on event_publication using hash (serialized_event);
create index event_publication_by_completion_date_idx on event_publication (completion_date);
