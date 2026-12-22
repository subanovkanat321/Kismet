-- Согласия. По каждой цели отдельное: человек может согласиться на анкету, но не на вопросы
-- о религии. У текста есть версия: в записи согласия видно, с каким именно текстом человек
-- согласился. Отзыв не удаляет строку, а ставит дату: история согласий — доказательство.
create table consent_texts
(
    purpose text not null check (purpose in ('PROFILE', 'RELIGION', 'HEALTH', 'PHOTO')),
    version int  not null,
    text_ru text not null,
    text_ky text not null,
    primary key (purpose, version)
);

-- user_id без внешнего ключа на users: модули не связаны таблицами (см. docs/ARCHITECTURE.md)
create table consents
(
    id           bigint generated always as identity primary key,
    user_id      bigint                   not null,
    purpose      text                     not null,
    version      int                      not null,
    given_at     timestamp with time zone not null,
    withdrawn_at timestamp with time zone,
    foreign key (purpose, version) references consent_texts (purpose, version)
);

-- Действующее согласие по цели у человека одно
create unique index consents_active_idx on consents (user_id, purpose) where withdrawn_at is null;

-- ЧЕРНОВИКИ. Настоящие тексты пишет юрист (docs/OPEN_QUESTIONS.md); они придут новой версией.
insert into consent_texts (purpose, version, text_ru, text_ky)
values ('PROFILE', 1,
        'Черновик. Я согласен(на), что сервис хранит и обрабатывает мою анкету, чтобы подбирать мне кандидатов для брака.',
        'Долбоор. Мага нике үчүн талапкерлерди тандоо максатында сервис анкетамды сактап, иштетишине макулмун.'),
       ('RELIGION', 1,
        'Черновик. Я согласен(на), что сервис хранит мои ответы о религии и использует их при подборе.',
        'Долбоор. Сервис менин дин боюнча жоопторумду сактап, тандоодо колдонушуна макулмун.'),
       ('HEALTH', 1,
        'Черновик. Я согласен(на), что сервис хранит мой ответ о здоровье. Его открывает только главный менеджер.',
        'Долбоор. Сервис ден соолук боюнча жообумду сакташына макулмун. Аны башкы менеджер гана ача алат.'),
       ('PHOTO', 1,
        'Черновик. Я согласен(на), что сервис хранит мои фото и показывает их только после взаимного интереса.',
        'Долбоор. Сервис сүрөттөрүмдү сактап, өз ара кызыгуудан кийин гана көрсөтүшүнө макулмун.');
