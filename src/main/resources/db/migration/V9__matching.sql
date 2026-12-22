-- Свойства вопросов, нужные расчёту совместимости.
alter table questions
    -- Вариант «пока не знаю»: с любым другим ответом даёт 75%
    add column neutral_value int,
    -- Вопрос об умении решать ссоры: считается не сходство, а средний уровень двоих
    add column skill         boolean not null default false,
    -- Исходный вопрос сервиса. Вопрос, добавленный менеджером позже, входит в расчёт после 30 ответов
    add column core          boolean not null default false;

update questions set core = true where id <= 36;
update questions set neutral_value = 4 where id = 8;
-- Сдержать гнев, говорить открыто, назвать обиду, попросить прощения, решить ссору вдвоём
update questions set skill = true where id in (20, 25, 26, 27, 28);

-- Процент совместимости: у каждой анкеты хранится до 50 лучших кандидатов.
-- Строка направленная: «для owner кандидат candidate подходит на percent».
create table match_scores
(
    owner_profile_id     bigint                   not null,
    candidate_profile_id bigint                   not null,
    percent              int                      not null,
    red_flags            int                      not null,
    rules_version        int                      not null,
    computed_at          timestamp with time zone not null,
    primary key (owner_profile_id, candidate_profile_id)
);

create index match_scores_candidate_idx on match_scores (candidate_profile_id);
