-- На каком языке человеку удобнее общаться: русский или кыргызский. Видят кандидаты и менеджер.
-- У анкет, заполненных раньше, поле пустое: человек выберет язык при следующей правке анкеты.
alter table profiles
    add column preferred_language text check (preferred_language in ('RUSSIAN', 'KYRGYZ'));
