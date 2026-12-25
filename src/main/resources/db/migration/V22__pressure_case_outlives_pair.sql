-- Сообщение о давлении — отдельное дело главного менеджера: оно не зависит от срока пары и остаётся,
-- даже если пару закрыл второй человек или срок. Снимает его только решение главного менеджера.

-- Пары, которые ждали главного менеджера ещё до V21. Тогда давление записывал менеджер после звонка,
-- и сторона оставалась только в истории пары (CALL_FEMALE_PRESSURE, CALL_MALE_PRESSURE). Без отметки
-- стороны такое дело не попало бы в список главного менеджера, а пара выглядела бы обычной для обоих.
-- Сторона и время берутся из последней такой записи: дело ждёт с того звонка, а не с обновления.
-- Счёт «не дозвонились» у этого человека обнуляется, как при новом сообщении о давлении: прежние
-- звонки менеджера к делу главного менеджера не относятся.
update pairs p
set female_pressure_at = case when e.type = 'CALL_FEMALE_PRESSURE' then e.created_at end,
    male_pressure_at   = case when e.type = 'CALL_MALE_PRESSURE' then e.created_at end,
    female_attempts    = case when e.type = 'CALL_FEMALE_PRESSURE' then 0 else p.female_attempts end,
    male_attempts      = case when e.type = 'CALL_MALE_PRESSURE' then 0 else p.male_attempts end
from (select distinct on (pair_id) pair_id, type, created_at
      from pair_events
      where type in ('CALL_FEMALE_PRESSURE', 'CALL_MALE_PRESSURE')
      order by pair_id, created_at desc, id desc) e
where e.pair_id = p.id
  and p.stage = 'ESCALATED'
  and p.male_pressure_at is null
  and p.female_pressure_at is null;

-- В истории стороны нет — дело на стороне девушки: позвонить нужно хотя бы одному из двоих
update pairs
set female_pressure_at = now(),
    female_attempts    = 0
where stage = 'ESCALATED'
  and male_pressure_at is null
  and female_pressure_at is null;

-- Список дел менеджера (PairRepository.findActive): просьбы о помощи и сообщения о давлении, в том
-- числе в закрытых парах. Условие индекса повторяет условие запроса — менять их нужно вместе.
drop index pairs_tasks_idx;
create index pairs_tasks_idx on pairs (id)
    where male_help_at is not null or female_help_at is not null
       or male_pressure_at is not null or female_pressure_at is not null;

-- Пары, которым пора закрыться (PairLifecycle.sweep). Пара с сообщением о давлении закрывается в тот
-- же срок, что и обычная: иначе по сроку второй человек понял бы, что о давлении сообщили.
drop index pairs_decide_idx;
create index pairs_decide_idx on pairs (decide_by) where stage in ('MUTUAL', 'ESCALATED');
