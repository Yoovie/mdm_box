-- ADR-031: record_version.status — хранимое временное состояние версии.
-- Допустимые значения: new | planned | current | expired | cancelled.
-- record_version.workflow_status остаётся отдельной осью согласования.

ALTER TABLE record_version
    ADD COLUMN status text;

-- У отклонённых версий cancelled_at фиксирует момент завершения workflow.
UPDATE record_version
SET cancelled_at = now()
WHERE workflow_status = 'rejected'
  AND cancelled_at IS NULL;

UPDATE record_version rv
SET status = CASE
    WHEN rv.workflow_status = 'rejected' THEN 'cancelled'
    WHEN rv.workflow_status <> 'approved' THEN 'new'
    WHEN rv.cancelled_at IS NOT NULL THEN 'cancelled'
    WHEN rv.is_current THEN 'current'
    WHEN rv.valid_from > now() THEN 'planned'
    ELSE 'expired'
END;

ALTER TABLE record_version
    ALTER COLUMN status SET DEFAULT 'new',
    ALTER COLUMN status SET NOT NULL;

ALTER TABLE record_version
    ADD CONSTRAINT record_version_status_check
    CHECK (status IN ('new', 'planned', 'current', 'expired', 'cancelled'));

-- Временной жизненный цикл согласован с workflow и признаком отмены.
ALTER TABLE record_version
    ADD CONSTRAINT record_version_lifecycle_check
    CHECK (
        (status = 'new' AND workflow_status IN ('draft', 'on_approval'))
        OR (status IN ('planned', 'current', 'expired')
            AND workflow_status = 'approved' AND cancelled_at IS NULL)
        OR (status = 'cancelled' AND cancelled_at IS NOT NULL)
    );

ALTER TABLE record_version_archive
    ADD COLUMN status text NOT NULL DEFAULT 'expired';

ALTER TABLE record_version_archive
    ADD CONSTRAINT record_version_archive_status_check
    CHECK (status IN ('new', 'planned', 'current', 'expired', 'cancelled'));

-- Перестраиваем сгенерированные expression-индексы на status = 'current'.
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
                || 'WHERE status = ''current'' AND workflow_status = ''approved''',
            CASE WHEN item.is_unique THEN 'UNIQUE ' ELSE '' END,
            item.index_name,
            item.table_name,
            item.expression);
    END LOOP;
END $$;

ALTER TABLE record_version
    DROP CONSTRAINT record_version_current_state_check;

ALTER TABLE record_version
    DROP COLUMN is_current;
