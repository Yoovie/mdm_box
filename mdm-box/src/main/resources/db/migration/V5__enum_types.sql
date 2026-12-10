-- Справочник enum-типов (используются в атрибутах сущностей и полях shared_type).
CREATE TABLE enum_type (
    code       text PRIMARY KEY,
    name       text        NOT NULL,
    options    jsonb       NOT NULL,
    created_at timestamptz NOT NULL DEFAULT now()
);

ALTER TABLE attribute
    ADD COLUMN enum_type text REFERENCES enum_type(code);
