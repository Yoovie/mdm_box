-- ADR-032: активная уникальность и очередь PENDING для match-ключей архивных записей.
-- record_version.record_active — технический признак активной записи для version-строки,
-- чтобы partial unique-индексы не включали архивные записи.
ALTER TABLE record_version
    ADD COLUMN record_active boolean NOT NULL DEFAULT true;

UPDATE record_version rv
SET record_active = (r.status = 'active')
FROM record r
WHERE rv.entity_id = r.entity_id
  AND rv.record_id = r.id;

CREATE TABLE create_pending_request (
    id                    uuid        NOT NULL DEFAULT gen_random_uuid() PRIMARY KEY,
    source_system         text        NOT NULL,
    source_request_id     text        NOT NULL,
    entity_code           text        NOT NULL REFERENCES entity(code),
    attributes            jsonb       NOT NULL,
    matched_golden_key    text        NOT NULL,
    matched_attribute_code text       NOT NULL,
    status                text        NOT NULL DEFAULT 'pending',
    resolution            text,
    result_golden_key     text,
    author                text,
    reason                text,
    created_at            timestamptz NOT NULL DEFAULT now(),
    resolved_at           timestamptz,
    UNIQUE (source_system, source_request_id, entity_code),
    CHECK (status IN ('pending', 'resolved', 'rejected'))
);

CREATE INDEX create_pending_request_status_idx
    ON create_pending_request (status, created_at);

-- Перестраиваем expression-индексы с учётом активного статуса записи.
DO $$
DECLARE
    item record;
BEGIN
    FOR item IN
        SELECT go.object_name,
               table_class.relname AS table_name,
               index_class.relname AS index_name,
               pg_index.indisunique AS is_unique,
               pg_get_expr(pg_index.indexprs, pg_index.indrelid) AS expression
        FROM generated_object go
        JOIN pg_namespace namespace
          ON namespace.nspname = current_schema()
        JOIN pg_class index_class
          ON index_class.relname = go.object_name
         AND index_class.relnamespace = namespace.oid
         AND index_class.relkind = 'i'
        JOIN pg_index
          ON pg_index.indexrelid = index_class.oid
        JOIN pg_class table_class
          ON table_class.oid = pg_index.indrelid
         AND table_class.relnamespace = namespace.oid
        WHERE go.object_type = 'index'
          AND pg_get_expr(pg_index.indexprs, pg_index.indrelid) IS NOT NULL
    LOOP
        EXECUTE format('DROP INDEX IF EXISTS %I', item.index_name);
        EXECUTE format(
            'CREATE %sINDEX %I ON %I (%s) '
                || 'WHERE status = ''current'' AND workflow_status = ''approved'' AND record_active',
            CASE WHEN item.is_unique THEN 'UNIQUE ' ELSE '' END,
            item.index_name,
            item.table_name,
            item.expression);
    END LOOP;
END $$;
