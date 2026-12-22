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
            assertEquals(11, result.migrationsExecuted);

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
                    "create_request_log", "record_change_request_log",
                    "outbox_event", "generated_object", "dq_rule", "dq_run", "dq_finding")),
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

            // V10: жизненный цикл версии записи и ограничение статусов записи.
            try (Connection c = ds.getConnection();
                 ResultSet rs = c.createStatement().executeQuery(
                         """
                         SELECT column_name
                         FROM information_schema.columns
                         WHERE table_schema = 'public' AND table_name = 'record_version'
                           AND column_name IN ('workflow_status', 'cancelled_at', 'is_current')
                         """)) {
                Set<String> columns = new HashSet<>();
                while (rs.next()) {
                    columns.add(rs.getString(1));
                }
                assertTrue(columns.containsAll(Set.of("workflow_status", "cancelled_at", "is_current")));
            }
        }
    }
}
