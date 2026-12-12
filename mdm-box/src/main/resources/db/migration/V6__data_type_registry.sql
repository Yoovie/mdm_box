-- Реестр типов данных: примитивы + перечисления + структурированные типы.
-- Пополняется при создании enum/structured типов, поддерживает редактирование и архивацию.
-- Атрибут сущности ссылается на реестр через type_code (FK).

CREATE TABLE data_type (
    code       text PRIMARY KEY,
    name       text        NOT NULL,
    kind       text        NOT NULL,
    status     text        NOT NULL DEFAULT 'active',
    options    jsonb,
    fields     jsonb,
    created_at timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT data_type_kind_check CHECK (kind IN ('primitive', 'enum', 'structured')),
    CONSTRAINT data_type_status_check CHECK (status IN ('active', 'archived'))
);

INSERT INTO data_type (code, name, kind, status) VALUES
    ('string',    'Строка',          'primitive', 'active'),
    ('integer',   'Целое число',     'primitive', 'active'),
    ('decimal',   'Десятичное число','primitive', 'active'),
    ('boolean',   'Логический',      'primitive', 'active'),
    ('date',      'Дата',            'primitive', 'active'),
    ('timestamp', 'Дата и время',    'primitive', 'active'),
    ('ref',       'Ссылка',          'primitive', 'active');

INSERT INTO data_type (code, name, kind, status, options)
SELECT code, name, 'enum', 'active', options
FROM enum_type;

INSERT INTO data_type (code, name, kind, status, fields)
SELECT code, name, 'structured', 'active', fields
FROM shared_type;

ALTER TABLE attribute ADD COLUMN type_code text;

UPDATE attribute
SET type_code = CASE
    WHEN data_type = 'enum' THEN enum_type
    WHEN data_type = 'composed' THEN composed_type
    ELSE data_type
END;

-- FK на реестр типов. NULL допускается только как защита от неожиданных legacy-данных.
ALTER TABLE attribute
    ADD CONSTRAINT attribute_type_code_fkey FOREIGN KEY (type_code) REFERENCES data_type(code);

CREATE INDEX attribute_type_code_idx ON attribute(type_code);
