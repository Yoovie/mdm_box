package io.mdmbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.ResultSet;
import java.util.HashSet;
import java.util.Set;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

/**
 * Проверка миграций на настоящем (embedded) PostgreSQL:
 * все платформенные таблицы создаются, партиционирование на месте.
 */
class FlywayMigrationTest {

    @Test
    void platformMigrationsApplyCleanly() throws Exception {
        try (EmbeddedPostgres pg = EmbeddedPostgres.start()) {
            DataSource ds = pg.getPostgresDatabase();
            Flyway flyway = Flyway.configure()
                    .dataSource(ds)
                    .locations("classpath:db/migration")
                    .load();
            var result = flyway.migrate();
            assertTrue(result.success);
            assertEquals(18, result.migrationsExecuted);

            Set<String> tables = new HashSet<>();
            try (Connection c = ds.getConnection();
                 ResultSet rs = c.createStatement().executeQuery(
                         "SELECT tablename FROM pg_tables WHERE schemaname = 'public'")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
            assertTrue(tables.containsAll(Set.of(
                    "entity", "entity_version", "attribute", "composed_type", "enum_type",
                    "data_type", "record", "record_version", "record_version_archive",
                    "create_request_log", "create_pending_request", "record_change_request_log",
                    "outbox_event", "generated_object", "dq_rule", "dq_run", "dq_finding",
                    "steward_task", "record_version_activation_log")),
                    "не хватает таблиц: " + tables);

            // record / record_version — партиционированные по LIST
            try (Connection c = ds.getConnection();
                 ResultSet rs = c.createStatement().executeQuery(
                         "SELECT COUNT(*) FROM pg_partitioned_table pt "
                         + "JOIN pg_class cl ON cl.oid = pt.partrelid "
                         + "WHERE cl.relname IN ('record', 'record_version', 'record_version_archive')")) {
                assertTrue(rs.next());
                assertEquals(3, rs.getInt(1));
            }

            // V12/V13: статусы версии записи и признак активной записи для уникальности.
            try (Connection c = ds.getConnection();
                 ResultSet rs = c.createStatement().executeQuery(
                         """
                         SELECT column_name
                         FROM information_schema.columns
                         WHERE table_schema = 'public' AND table_name = 'record_version'
                           AND column_name IN ('status', 'workflow_status', 'cancelled_at',
                                               'record_active')
                         """)) {
                Set<String> columns = new HashSet<>();
                while (rs.next()) {
                    columns.add(rs.getString(1));
                }
                assertTrue(columns.containsAll(Set.of(
                        "status", "workflow_status", "cancelled_at", "record_active")));
            }

            // V14: единые request_source_system/request_id в журналах запросов.
            try (Connection c = ds.getConnection();
                 ResultSet rs = c.createStatement().executeQuery(
                         """
                         SELECT table_name
                         FROM information_schema.columns
                         WHERE table_schema = 'public'
                           AND table_name IN ('create_request_log', 'create_pending_request',
                                              'record_change_request_log')
                           AND column_name IN ('request_source_system', 'request_id')
                         GROUP BY table_name
                         HAVING COUNT(*) = 2
                         """)) {
                int tablesWithRequestFields = 0;
                while (rs.next()) {
                    tablesWithRequestFields++;
                }
                assertEquals(3, tablesWithRequestFields);
            }
            try (Connection c = ds.getConnection();
                 ResultSet rs = c.createStatement().executeQuery(
                         """
                         SELECT COUNT(*)
                         FROM information_schema.columns
                         WHERE table_schema = 'public'
                           AND table_name IN ('create_request_log', 'create_pending_request',
                                              'record_change_request_log')
                           AND column_name IN ('source_system', 'source_request_id')
                         """)) {
                assertTrue(rs.next());
                assertEquals(0, rs.getInt(1));
            }

            // V15: record_version и entity_version — раздельные поля конверта outbox.
            try (Connection c = ds.getConnection();
                 ResultSet rs = c.createStatement().executeQuery(
                         """
                         SELECT column_name
                         FROM information_schema.columns
                         WHERE table_schema = 'public' AND table_name = 'outbox_event'
                           AND column_name IN ('record_version', 'entity_version')
                         """)) {
                Set<String> columns = new HashSet<>();
                while (rs.next()) {
                    columns.add(rs.getString(1));
                }
                assertTrue(columns.containsAll(Set.of("record_version", "entity_version")));
            }

            // V16: задачи data steward для проверки DQ-правил.
            try (Connection c = ds.getConnection();
                 ResultSet rs = c.createStatement().executeQuery(
                         """
                         SELECT column_name
                         FROM information_schema.columns
                         WHERE table_schema = 'public' AND table_name = 'steward_task'
                           AND column_name IN ('task_type', 'rule_code', 'details', 'status',
                                               'author', 'reason')
                         """)) {
                Set<String> columns = new HashSet<>();
                while (rs.next()) {
                    columns.add(rs.getString(1));
                }
                assertTrue(columns.containsAll(Set.of(
                        "task_type", "rule_code", "details", "status", "author", "reason")));
            }
            // V18: тип конфликта PENDING-заявки.
            try (Connection c = ds.getConnection();
                 ResultSet rs = c.createStatement().executeQuery(
                         """
                         SELECT column_name
                         FROM information_schema.columns
                         WHERE table_schema = 'public' AND table_name = 'create_pending_request'
                           AND column_name = 'conflict_type'
                         """)) {
                assertTrue(rs.next());
            }
        }
    }
}
