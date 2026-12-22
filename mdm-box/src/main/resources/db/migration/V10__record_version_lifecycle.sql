-- Жизненный цикл версии записи (ADR-028):
--   workflow_status — воронка согласования версии (draft/on_approval/approved/rejected);
--   cancelled_at   — отмена запланированной версии без физического удаления;
--   is_current     — технический указатель текущей версии для индексов и ограничений.
--
-- record.status остаётся статусом записи: active | archived | merged_away.
-- Временное состояние версии (planned/current/expired) выводится из
-- workflow_status, cancelled_at, is_current и valid_from/valid_to.

ALTER TABLE record
    ADD CONSTRAINT record_status_check
    CHECK (status IN ('active', 'archived', 'merged_away'));

ALTER TABLE record_version
    ADD COLUMN workflow_status text NOT NULL DEFAULT 'approved',
    ADD COLUMN cancelled_at timestamptz,
    ADD COLUMN is_current boolean NOT NULL DEFAULT false;

ALTER TABLE record_version
    ADD CONSTRAINT record_version_workflow_status_check
    CHECK (workflow_status IN ('draft', 'on_approval', 'approved', 'rejected'));

-- Текущей может быть только утверждённая и не отменённая версия.
ALTER TABLE record_version
    ADD CONSTRAINT record_version_current_state_check
    CHECK (NOT is_current OR (workflow_status = 'approved' AND cancelled_at IS NULL));

ALTER TABLE record_version_archive
    ADD COLUMN workflow_status text NOT NULL DEFAULT 'approved',
    ADD COLUMN cancelled_at timestamptz;

ALTER TABLE record_version_archive
    ADD CONSTRAINT record_version_archive_workflow_status_check
    CHECK (workflow_status IN ('draft', 'on_approval', 'approved', 'rejected'));

-- Все существующие версии создавались в упрощённом режиме и считаются утверждёнными.
UPDATE record_version rv
SET is_current = true
FROM record r
WHERE rv.id = r.current_version_id
  AND rv.entity_id = r.entity_id;

-- Перестраиваем уже сгенерированные expression-индексы: предикат
-- valid_to = 'infinity' переставал означать «текущая версия» при наличии
-- запланированной будущей версии. Новый предикат привязан к is_current.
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
            'CREATE %sINDEX %I ON %I (%s) WHERE is_current AND workflow_status = ''approved''',
            CASE WHEN item.is_unique THEN 'UNIQUE ' ELSE '' END,
            item.index_name,
            item.table_name,
            item.expression);
    END LOOP;
END $$;
