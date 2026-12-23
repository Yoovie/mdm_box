-- ADR-042: PENDING-заявка различает конфликт с ключом архивной записи
-- и с ключом, зарезервированным planned-версией активной записи.
ALTER TABLE create_pending_request
    ADD COLUMN conflict_type text NOT NULL DEFAULT 'archived_key';

ALTER TABLE create_pending_request
    ADD CONSTRAINT create_pending_request_conflict_type_check
    CHECK (conflict_type IN ('archived_key', 'planned_key'));
