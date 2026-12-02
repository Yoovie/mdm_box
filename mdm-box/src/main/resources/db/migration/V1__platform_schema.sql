-- ============================================================================
-- MDM-box, V1: платформенная схема
-- Метамодель (фиксированные реляционные таблицы, ADR-016) +
-- записи (jsonb-версии, ADR-003; LIST-партиции по entity_id, ADR-017) +
-- create-request log (идемпотентность, ADR-005) + outbox (ADR-007/020).
-- Целевая СУБД — только PostgreSQL (ADR-018).
-- ============================================================================

-- ---------------------------------------------------------------------------
-- Метамодель
-- ---------------------------------------------------------------------------

-- Композитные типы (address, contact, ...) из контент-пака / пользовательские.
-- fields — jsonb-описание вложенных полей (код, тип, обязательность, валидация).
CREATE TABLE shared_type (
    code        text PRIMARY KEY,
    name        text        NOT NULL,
    fields      jsonb       NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE entity (
    id          bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code        text        NOT NULL UNIQUE,          -- legal_entity, person, ...
    name        text        NOT NULL,
    kind        text        NOT NULL DEFAULT 'flat',  -- flat | hierarchical (ADR-024: иерархия — итерация 2)
    key_prefix  text        NOT NULL,                 -- префикс golden key (ADR-019), напр. LE
    status      text        NOT NULL DEFAULT 'active',
    created_at  timestamptz NOT NULL DEFAULT now()
);

-- Версия метамодели сущности: draft -> published -> superseded (ADR-016).
CREATE TABLE entity_version (
    id           bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    entity_id    bigint      NOT NULL REFERENCES entity(id),
    version      int         NOT NULL,
    status       text        NOT NULL DEFAULT 'draft',  -- draft | published | superseded
    published_at timestamptz,
    created_at   timestamptz NOT NULL DEFAULT now(),
    UNIQUE (entity_id, version)
);

-- Атрибут — в контексте конкретной версии сущности. Изменение состава =
-- новая entity_version, старая не мутирует (ADR-016).
CREATE TABLE attribute (
    id                 bigint  GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    entity_version_id  bigint  NOT NULL REFERENCES entity_version(id),
    code               text    NOT NULL,
    name               text    NOT NULL,
    data_type          text    NOT NULL,              -- string | integer | decimal | boolean | date | timestamp | enum | ref | composed
    required           boolean NOT NULL DEFAULT false,
    match_key          boolean NOT NULL DEFAULT false, -- участвует в точном матчинге (MVP)
    unique_per_entity  boolean NOT NULL DEFAULT false, -- генерит unique-индекс (ADR-003)
    personal_data      boolean NOT NULL DEFAULT false,
    ref_targets        jsonb,                          -- для ref: список кодов целевых сущностей (полиморфные ссылки)
    enum_options       jsonb,                          -- для enum: допустимые значения
    composed_type      text    REFERENCES shared_type(code), -- для composed
    validation         jsonb,                          -- regex, min/max и т.п.
    deprecated         boolean NOT NULL DEFAULT false,
    UNIQUE (entity_version_id, code)
);

-- ---------------------------------------------------------------------------
-- Записи. LIST-партиционирование по entity_id (ADR-017).
-- Партиции создаёт GenerationService при публикации сущности:
--   record_<code> / record_version_<code> / record_version_archive_<code>.
-- Дефолтных партиций нет намеренно: запись вне опубликованной сущности —
-- это ошибка, а не повод складывать данные «куда-нибудь».
-- ---------------------------------------------------------------------------

CREATE TABLE record (
    id                 bigint      GENERATED ALWAYS AS IDENTITY,
    entity_id          bigint      NOT NULL REFERENCES entity(id),
    golden_key         text        NOT NULL,          -- LE-000123 (ADR-004/019)
    status             text        NOT NULL DEFAULT 'active',  -- active | merged_away | archived
    current_version_id bigint,                        -- указатель на record_version; FK не ставим (циклическая ссылка), целостность — в коде
    created_at         timestamptz NOT NULL DEFAULT now(),
    updated_at         timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (id, entity_id),
    UNIQUE (golden_key, entity_id)
) PARTITION BY LIST (entity_id);

-- Версия записи. Штампуется entity_version_id один раз при создании (write-once,
-- ADR-016). value — jsonb-документ по схеме той версии метамодели (ADR-003).
CREATE TABLE record_version (
    id                bigint      GENERATED ALWAYS AS IDENTITY,
    entity_id         bigint      NOT NULL,           -- денормализация = ключ партиционирования
    record_id         bigint      NOT NULL,
    entity_version_id bigint      NOT NULL REFERENCES entity_version(id),
    version           int         NOT NULL,
    value             jsonb       NOT NULL,
    valid_from        timestamptz NOT NULL DEFAULT now(),
    valid_to          timestamptz NOT NULL DEFAULT 'infinity',
    author            text,
    change_reason     text,
    created_at        timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (id, entity_id),
    UNIQUE (record_id, version, entity_id),
    FOREIGN KEY (record_id, entity_id) REFERENCES record (id, entity_id)
) PARTITION BY LIST (entity_id);

-- Архив старых версий. Заполняет retention-job (ADR-017, вариант Б).
CREATE TABLE record_version_archive (
    id                bigint      NOT NULL,
    entity_id         bigint      NOT NULL,
    record_id         bigint      NOT NULL,
    entity_version_id bigint      NOT NULL,
    version           int         NOT NULL,
    value             jsonb       NOT NULL,
    valid_from        timestamptz NOT NULL,
    valid_to          timestamptz NOT NULL,
    author            text,
    change_reason     text,
    created_at        timestamptz NOT NULL,
    archived_at       timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (id, entity_id)
) PARTITION BY LIST (entity_id);

-- ---------------------------------------------------------------------------
-- Идемпотентность create-request (ADR-005): повторный запрос с тем же
-- (source_system, source_request_id, entity_code) возвращает сохранённый
-- результат, а не создаёт дубль.
-- ---------------------------------------------------------------------------

CREATE TABLE create_request_log (
    id                bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    source_system     text        NOT NULL,
    source_request_id text        NOT NULL,
    entity_code       text        NOT NULL,
    result            text        NOT NULL,           -- OK_NEW | OK_EXISTING | REJECTED
    golden_key        text,
    errors            jsonb,
    created_at        timestamptz NOT NULL DEFAULT now(),
    UNIQUE (source_system, source_request_id, entity_code)
);

-- ---------------------------------------------------------------------------
-- Outbox (ADR-020). Конверт по ADR-007:
-- message_id, event_type, entity_type + golden key, entity_version,
-- occurred_at, source_system, correlation_id, schema_version; payload = полный
-- снапшот записи. Релей (Kafka — итерация 2) читает WHERE published_at IS NULL.
-- ---------------------------------------------------------------------------

CREATE TABLE outbox_event (
    message_id     uuid        NOT NULL DEFAULT gen_random_uuid() PRIMARY KEY,
    event_type     text        NOT NULL,        -- Created | Updated | Merged | Deactivated
    entity_type    text        NOT NULL,        -- код сущности
    entity_key     text        NOT NULL,        -- golden key
    entity_version int         NOT NULL,        -- версия метамодели сущности
    source_system  text,
    correlation_id text,
    schema_version int         NOT NULL DEFAULT 1,
    payload        jsonb       NOT NULL,
    occurred_at    timestamptz NOT NULL DEFAULT now(),
    published_at   timestamptz
);

CREATE INDEX outbox_unpublished_idx ON outbox_event (occurred_at)
    WHERE published_at IS NULL;
