-- Контекст исходного изменения нужен scheduler'у активации, чтобы его outbox-конверт
-- совпадал с конвертом немедленного обновления (ADR-006/007).
ALTER TABLE record_version
    ADD COLUMN source_system text,
    ADD COLUMN correlation_id text;

ALTER TABLE record_version_archive
    ADD COLUMN source_system text,
    ADD COLUMN correlation_id text;
