-- Знакомство без звонка менеджера. После взаимного интереса каждый сам решает, обмениваться ли
-- телефонами: записаны два согласия — номера открываются обоим. Менеджер звонит, только если
-- человек сам попросил помочь.

-- Стадии. MUTUAL — взаимный интерес, каждый решает сам; ESCALATED — кто-то из двоих сообщил, что на
-- него давят, дело у главного менеджера; INTRODUCED — телефоны открыты; ENGAGED — сватовство или
-- никах; CLOSED — закрыта. Паузы «не дозвонились» больше нет: такие пары снова ждут решения.
alter table pairs drop constraint pairs_stage_check;
update pairs set stage = 'MUTUAL' where stage in ('CALLING', 'PAUSED');
alter table pairs add constraint pairs_stage_check
    check (stage in ('MUTUAL', 'ESCALATED', 'INTRODUCED', 'ENGAGED', 'CLOSED'));

-- Срок звонка менеджера стал сроком решения: пара, где за это время не записаны два согласия,
-- закрывается сама. Уже идущим парам срок даётся заново — 14 дней с этой минуты.
drop index pairs_tasks_idx;
alter table pairs rename column call_due_at to decide_by;
update pairs set decide_by = now() + interval '14 days' where stage in ('MUTUAL', 'ESCALATED');

-- Согласие — только «да» самого человека. «Подумаю» записывал менеджер после звонка.
alter table pairs drop constraint pairs_male_consent_check;
alter table pairs drop constraint pairs_female_consent_check;
update pairs set male_consent = null where male_consent = 'THINKING';
update pairs set female_consent = null where female_consent = 'THINKING';
alter table pairs add constraint pairs_male_consent_check check (male_consent = 'YES');
alter table pairs add constraint pairs_female_consent_check check (female_consent = 'YES');

alter table pairs
    -- Когда сторона попросила менеджера помочь (пусто — не просила)
    add column male_help_at        timestamp with time zone,
    add column female_help_at      timestamp with time zone,
    -- Когда сторона сообщила, что на неё давят (пусто — не сообщала). По этой отметке главный
    -- менеджер знает, кому звонить; второй стороне она не показывается
    add column male_pressure_at    timestamp with time zone,
    add column female_pressure_at  timestamp with time zone,
    -- Когда сторона отметила «мы договорились о сватовстве или никахе»
    add column male_engaged_at     timestamp with time zone,
    add column female_engaged_at   timestamp with time zone;

-- Паузы, перезвонов и звонков «как дела» больше нет
alter table pairs
    drop column paused_until,
    drop column resumed_after_pause,
    drop column followup7_at,
    drop column followup30_at,
    drop column male_next_call_at,
    drop column female_next_call_at;

-- Список дел менеджера (PairRepository.findActive) читает только пары, где его просили помочь, и
-- дела главного менеджера. Условие индекса повторяет условие запроса — менять их нужно вместе.
create index pairs_tasks_idx on pairs (id)
    where stage = 'ESCALATED' or male_help_at is not null or female_help_at is not null;

-- Пары, которым пора закрыться: раз в минуту их ищет PairLifecycle.sweep
create index pairs_decide_idx on pairs (decide_by) where stage = 'MUTUAL';
