-- ADR-041: журнал ошибок активации planned-версий записей.
-- Незакрытая строка (resolved_at IS NULL) исключает версию из повторных
-- попыток активации; задача стюарду создаётся в той же транзакции.
CREATE TABLE record_version_activation_log (
    id                bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    entity_id         bigint      NOT NULL,
    record_version_id bigint      NOT NULL,
    error_message     text        NOT NULL,
    task_id           uuid        REFERENCES steward_task(id),
    failed_at         timestamptz NOT NULL DEFAULT now(),
    resolved_at       timestamptz,
    FOREIGN KEY (record_version_id, entity_id)
        REFERENCES record_version (id, entity_id)
);

CREATE UNIQUE INDEX record_version_activation_log_active_uq
    ON record_version_activation_log (entity_id, record_version_id)
    WHERE resolved_at IS NULL;

CREATE INDEX record_version_activation_log_version_idx
    ON record_version_activation_log (entity_id, record_version_id, failed_at DESC);
