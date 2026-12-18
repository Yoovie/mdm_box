-- DQ-правила и история проверок.
-- Правило привязано к сущности и, для атрибутных проверок, к атрибуту published-версии.
-- Правила не меняют записи: проверка только читает текущие версии и пишет findings.

CREATE TABLE dq_rule (
    id             bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    code           text        NOT NULL UNIQUE,
    name           text        NOT NULL,
    entity_code    text        NOT NULL REFERENCES entity(code),
    attribute_code text,                                  -- NULL для правил уровня записи
    rule_type      text        NOT NULL,                  -- required|regex|length|range|unique|ref_exists|freshness
    severity       text        NOT NULL DEFAULT 'error',  -- error|warning
    params         jsonb       NOT NULL DEFAULT '{}'::jsonb,
    description    text,
    status         text        NOT NULL DEFAULT 'active', -- active|archived
    created_at     timestamptz NOT NULL DEFAULT now(),
    updated_at     timestamptz NOT NULL DEFAULT now(),
    CHECK (status IN ('active', 'archived')),
    CHECK (severity IN ('error', 'warning'))
);

CREATE INDEX dq_rule_entity_idx ON dq_rule (entity_code, status);

CREATE TABLE dq_run (
    id             uuid        NOT NULL DEFAULT gen_random_uuid() PRIMARY KEY,
    entity_code    text        REFERENCES entity(code),   -- NULL = все сущности с правилами
    status         text        NOT NULL DEFAULT 'running', -- running|completed|failed
    started_at     timestamptz NOT NULL DEFAULT now(),
    finished_at    timestamptz,
    records_checked integer    NOT NULL DEFAULT 0,
    rules_checked  integer     NOT NULL DEFAULT 0,
    findings       integer     NOT NULL DEFAULT 0,
    errors         integer     NOT NULL DEFAULT 0,
    error_message  text,
    CHECK (status IN ('running', 'completed', 'failed'))
);

CREATE INDEX dq_run_started_idx ON dq_run (started_at DESC);

CREATE TABLE dq_finding (
    id             bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    run_id         uuid        NOT NULL REFERENCES dq_run(id) ON DELETE CASCADE,
    rule_code      text        NOT NULL,
    rule_name      text        NOT NULL,
    severity       text        NOT NULL,
    entity_code    text        NOT NULL,
    golden_key     text,
    attribute_code text,
    message        text        NOT NULL,
    created_at     timestamptz NOT NULL DEFAULT now()
);

CREATE INDEX dq_finding_run_idx ON dq_finding (run_id);
