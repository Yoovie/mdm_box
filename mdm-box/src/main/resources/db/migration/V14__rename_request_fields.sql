-- ADR-033: единые имена полей запроса request_source_system и request_id.
-- Исторические миграции V1/V8/V13 не редактируются; переименовываем колонки
-- журналов запросов и очереди PENDING. Данные и уникальные ограничения сохраняются.
ALTER TABLE create_request_log
    RENAME COLUMN source_system TO request_source_system;
ALTER TABLE create_request_log
    RENAME COLUMN source_request_id TO request_id;

ALTER TABLE create_pending_request
    RENAME COLUMN source_system TO request_source_system;
ALTER TABLE create_pending_request
    RENAME COLUMN source_request_id TO request_id;

ALTER TABLE record_change_request_log
    RENAME COLUMN source_system TO request_source_system;
ALTER TABLE record_change_request_log
    RENAME COLUMN source_request_id TO request_id;
