-- ADR-037: общая очередь задач data steward. Первый тип — проверка DQ-правил
-- после публикации новой версии метамодели.
CREATE TABLE steward_task (
    id             uuid        NOT NULL DEFAULT gen_random_uuid() PRIMARY KEY,
    task_type      text        NOT NULL,
    entity_code    text        NOT NULL REFERENCES entity(code),
    attribute_code text,
    rule_code      text,
    details        jsonb       NOT NULL DEFAULT '{}'::jsonb,
    status         text        NOT NULL DEFAULT 'open',
    author         text,
    resolution     text,
    reason         text,
    created_at     timestamptz NOT NULL DEFAULT now(),
    resolved_at    timestamptz,
    CHECK (status IN ('open', 'resolved', 'rejected'))
);

CREATE INDEX steward_task_status_idx ON steward_task (status, created_at, id);
CREATE INDEX steward_task_entity_idx ON steward_task (entity_code, task_type, status);
