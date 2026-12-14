-- Журнал массовых изменений существующих записей через CSV:
-- обновление (UPDATE) и архивация (DEACTIVATE).
-- Ключ повторного запроса — operation + source_system + source_request_id + entity_code,
-- как у create_request_log. Без журнала повторная загрузка файла создавала бы
-- лишние версии (update) или повторно писала событие Deactivated.

CREATE TABLE record_change_request_log (
    id                bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    operation         text        NOT NULL,            -- UPDATE | DEACTIVATE
    source_system     text        NOT NULL,
    source_request_id text        NOT NULL,
    entity_code       text        NOT NULL,
    golden_key        text        NOT NULL,
    result            text        NOT NULL,            -- OK_UPDATED | OK_ARCHIVED | REJECTED
    record_version    integer,
    errors            jsonb,
    created_at        timestamptz NOT NULL DEFAULT now(),
    UNIQUE (operation, source_system, source_request_id, entity_code)
);
