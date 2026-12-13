-- Политика маскирования атрибутов сущности.
-- none — без маскирования (по умолчанию), full — значение скрывается целиком,
-- partial — скрываются выбранные поля структурного типа (masking_fields).
ALTER TABLE attribute ADD COLUMN masking_policy text NOT NULL DEFAULT 'none';
ALTER TABLE attribute ADD COLUMN masking_fields jsonb;

ALTER TABLE attribute
    ADD CONSTRAINT attribute_masking_policy_check
    CHECK (masking_policy IN ('none', 'full', 'partial'));

-- Частичное маскирование осмысленно только для структурного типа.
ALTER TABLE attribute
    ADD CONSTRAINT attribute_masking_partial_check
    CHECK (masking_policy <> 'partial' OR data_type = 'composed');
