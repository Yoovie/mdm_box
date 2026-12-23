package io.mdmbox.records.store;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import io.mdmbox.common.ApiDates;

/**
 * Доступ к записям и их версиям (ADR-003/016/017).
 * Чтение идёт по партициям через entity_id — секционирование прозрачно.
 */
@Repository
public class RecordRepository {

    public record RecordRow(long id, long entityId, String goldenKey, String status,
                            Long currentVersionId) {}

    public record VersionRow(long id, long recordId, long entityVersionId, int version,
                             String value, String validFrom, String validTo,
                             String workflowStatus, String cancelledAt, String status) {}

    public record RecordListRow(long id, String goldenKey, String status, int version,
                                long entityVersionId, String validFrom, String value) {}

    public record VersionHistoryRow(int version, long entityVersionId, String validFrom, String validTo,
                                    String author, String changeReason, String value,
                                    String workflowStatus, String cancelledAt, String status) {}

    public record ExportVersionRow(int version, long entityVersionId, String validFrom, String validTo,
                                   String author, String changeReason, String createdAt, String value) {}

    public record DqRecordRow(long id, String goldenKey, String status, int version,
                              long entityVersionId, String value, java.time.OffsetDateTime updatedAt) {}

    public record ActivationRow(long id, long entityId, long recordId, String entityCode,
                                String goldenKey, int version, int entityVersion, String value,
                                String recordStatus, String validFrom, String validTo,
                                String sourceSystem, String correlationId) {}

    public record KeyHolder(String goldenKey, int version, boolean current, String recordStatus) {}

    private static final RowMapper<RecordRow> RECORD_MAPPER = (rs, n) -> new RecordRow(
            rs.getLong("id"), rs.getLong("entity_id"), rs.getString("golden_key"),
            rs.getString("status"), rs.getObject("current_version_id", Long.class));

    private static final RowMapper<VersionRow> VERSION_MAPPER = (rs, n) -> new VersionRow(
            rs.getLong("id"), rs.getLong("record_id"), rs.getLong("entity_version_id"),
            rs.getInt("version"), rs.getString("value"),
            ApiDates.iso(rs.getString("valid_from")), ApiDates.iso(rs.getString("valid_to")),
            rs.getString("workflow_status"), ApiDates.iso(rs.getString("cancelled_at")),
            rs.getString("status"));

    private final JdbcTemplate jdbc;

    public RecordRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long nextGoldenSeq(long entityId) {
        Long seq = jdbc.queryForObject(
                "SELECT nextval('golden_seq_" + entityId + "')", Long.class);
        return seq;
    }

    public long insertRecord(long entityId, String goldenKey) {
        Long id = jdbc.queryForObject(
                "INSERT INTO record (entity_id, golden_key) VALUES (?, ?) RETURNING id",
                Long.class, entityId, goldenKey);
        return id;
    }

    public long insertVersion(long entityId, long recordId, long entityVersionId,
                              int version, String valueJson, String author, String changeReason,
                              String validFrom, String sourceSystem, String correlationId,
                              String workflowStatus, String status, boolean recordActive) {
        Long id = jdbc.queryForObject(
                """
                INSERT INTO record_version (entity_id, record_id, entity_version_id,
                                            version, value, author, change_reason, valid_from,
                                            source_system, correlation_id, workflow_status, status,
                                            record_active)
                VALUES (?, ?, ?, ?, ?::jsonb, ?, ?, COALESCE(?::timestamptz, now()), ?, ?, ?, ?, ?)
                RETURNING id
                """,
                Long.class, entityId, recordId, entityVersionId, version, valueJson,
                author, changeReason, validFrom, sourceSystem, correlationId,
                workflowStatus, status, recordActive);
        return id;
    }

    public void setRecordActive(long entityId, long versionId, boolean active) {
        jdbc.update(
                "UPDATE record_version SET record_active = ? WHERE id = ? AND entity_id = ?",
                active, versionId, entityId);
    }

    public void setCurrentRecordActive(long entityId, long recordId, boolean active) {
        jdbc.update(
                """
                UPDATE record_version
                SET record_active = ?
                WHERE entity_id = ? AND record_id = ? AND status = 'current'
                """,
                active, entityId, recordId);
    }

    public void updateCurrentVersion(long entityId, long recordId, long versionId) {
        jdbc.update(
                """
                UPDATE record_version
                SET status = 'expired'
                WHERE entity_id = ? AND record_id = ? AND status = 'current' AND id <> ?
                """,
                entityId, recordId, versionId);
        int updated = jdbc.update(
                """
                UPDATE record
                SET current_version_id = ?, updated_at = now()
                WHERE id = ? AND entity_id = ?
                  AND EXISTS (
                      SELECT 1 FROM record_version rv
                      WHERE rv.id = ? AND rv.entity_id = ?
                        AND rv.workflow_status = 'approved'
                        AND rv.cancelled_at IS NULL
                        AND rv.status IN ('current', 'planned')
                  )
                """,
                versionId, recordId, entityId, versionId, entityId);
        if (updated == 0) {
            throw new IllegalStateException(
                    "нельзя сделать текущей неутверждённую или отменённую версию " + versionId);
        }
        jdbc.update(
                """
                UPDATE record_version
                SET status = 'current'
                WHERE id = ? AND entity_id = ? AND workflow_status = 'approved' AND cancelled_at IS NULL
                """,
                versionId, entityId);
    }

    public void updateStatus(long entityId, long recordId, String status) {
        jdbc.update(
                "UPDATE record SET status = ?, updated_at = now() WHERE id = ? AND entity_id = ?",
                status, recordId, entityId);
    }

    public void closeVersion(long entityId, long versionId, String validTo) {
        jdbc.update(
                """
                UPDATE record_version
                SET valid_to = COALESCE(?::timestamptz, now())
                WHERE id = ? AND entity_id = ?
                """,
                validTo, versionId, entityId);
    }

    public void expireVersion(long entityId, long versionId) {
        jdbc.update(
                "UPDATE record_version SET status = 'expired' WHERE id = ? AND entity_id = ? AND status = 'current'",
                versionId, entityId);
    }

    public Optional<VersionRow> findVersion(long entityId, long recordId, int version) {
        List<VersionRow> rows = jdbc.query(
                """
                SELECT * FROM record_version
                WHERE entity_id = ? AND record_id = ? AND version = ?
                """,
                VERSION_MAPPER, entityId, recordId, version);
        return rows.stream().findFirst();
    }

    public Optional<VersionRow> findPlannedVersion(long entityId, long recordId, int afterVersion) {
        List<VersionRow> rows = jdbc.query(
                """
                SELECT * FROM record_version
                WHERE entity_id = ? AND record_id = ? AND version > ?
                  AND status = 'planned'
                  AND workflow_status = 'approved'
                  AND cancelled_at IS NULL
                ORDER BY version DESC
                LIMIT 1
                """,
                VERSION_MAPPER, entityId, recordId, afterVersion);
        return rows.stream().findFirst();
    }

    public boolean cancelVersion(long entityId, long versionId) {
        return jdbc.update(
                """
                UPDATE record_version
                SET status = 'cancelled', cancelled_at = now()
                WHERE id = ? AND entity_id = ? AND status = 'planned' AND cancelled_at IS NULL
                """,
                versionId, entityId) > 0;
    }

    public void reopenVersion(long entityId, long versionId) {
        jdbc.update(
                "UPDATE record_version SET valid_to = 'infinity' WHERE id = ? AND entity_id = ?",
                versionId, entityId);
    }

    public int nextVersionNumber(long entityId, long recordId) {
        Integer next = jdbc.queryForObject(
                """
                SELECT COALESCE(MAX(version), 0) + 1
                FROM record_version
                WHERE entity_id = ? AND record_id = ?
                """,
                Integer.class, entityId, recordId);
        return next == null ? 1 : next;
    }

    public boolean hasPendingVersion(long entityId, long recordId, int currentVersion) {
        Boolean result = jdbc.queryForObject(
                """
                SELECT EXISTS (
                    SELECT 1 FROM record_version
                    WHERE entity_id = ? AND record_id = ? AND version > ?
                      AND status IN ('new', 'planned') AND cancelled_at IS NULL
                )
                """,
                Boolean.class, entityId, recordId, currentVersion);
        return Boolean.TRUE.equals(result);
    }

    public boolean validFromBeforeVersion(long entityId, long versionId, String validFrom) {
        Boolean result = jdbc.queryForObject(
                """
                SELECT ?::timestamptz < valid_from FROM record_version
                WHERE id = ? AND entity_id = ?
                """,
                Boolean.class, validFrom, versionId, entityId);
        return Boolean.TRUE.equals(result);
    }

    public List<ActivationRow> findDueVersionsForActivation(int limit) {
        return jdbc.query(
                """
                SELECT rv.id, rv.entity_id, rv.record_id, e.code AS entity_code,
                       r.golden_key, rv.version, ev.version AS entity_version,
                       rv.value, r.status AS record_status, rv.valid_from, rv.valid_to,
                       rv.source_system, rv.correlation_id
                FROM record r
                JOIN record_version current
                  ON current.id = r.current_version_id AND current.entity_id = r.entity_id
                JOIN record_version rv
                  ON rv.record_id = r.id AND rv.entity_id = r.entity_id
                 AND rv.version > current.version
                 AND rv.status = 'planned'
                 AND rv.workflow_status = 'approved'
                 AND rv.cancelled_at IS NULL
                JOIN entity e ON e.id = r.entity_id
                JOIN entity_version ev ON ev.id = rv.entity_version_id
                WHERE r.status = 'active' AND rv.valid_from <= now()
                  AND NOT EXISTS (
                      SELECT 1 FROM record_version_activation_log log
                      WHERE log.entity_id = rv.entity_id
                        AND log.record_version_id = rv.id
                        AND log.resolved_at IS NULL
                  )
                ORDER BY r.entity_id, r.id, rv.version
                LIMIT ?
                FOR UPDATE OF r SKIP LOCKED
                """,
                (rs, n) -> new ActivationRow(
                        rs.getLong("id"), rs.getLong("entity_id"), rs.getLong("record_id"),
                        rs.getString("entity_code"), rs.getString("golden_key"),
                        rs.getInt("version"), rs.getInt("entity_version"), rs.getString("value"),
                        rs.getString("record_status"), ApiDates.iso(rs.getString("valid_from")),
                        ApiDates.iso(rs.getString("valid_to")),
                        rs.getString("source_system"), rs.getString("correlation_id")),
                limit);
    }

    /**
     * Фиксирует ошибку активации planned-версии. Если незакрытая ошибка уже есть,
     * возвращает пустой Optional (повторная задача не создаётся).
     */
    public Optional<Long> insertActivationFailure(long entityId, long recordVersionId,
                                                  String errorMessage) {
        List<Long> ids = jdbc.query(
                """
                INSERT INTO record_version_activation_log
                    (entity_id, record_version_id, error_message)
                VALUES (?, ?, ?)
                ON CONFLICT (entity_id, record_version_id) WHERE resolved_at IS NULL
                DO NOTHING
                RETURNING id
                """,
                (rs, n) -> rs.getLong("id"),
                entityId, recordVersionId, errorMessage);
        return ids.stream().findFirst();
    }

    public void linkActivationFailureTask(long logId, UUID taskId) {
        jdbc.update(
                "UPDATE record_version_activation_log SET task_id = ? WHERE id = ?",
                taskId, logId);
    }

    /** Закрывает незакрытую ошибку активации после решения стюарда «Решено». */
    public boolean resolveActivationFailure(UUID taskId) {
        return jdbc.update(
                """
                UPDATE record_version_activation_log
                SET resolved_at = now()
                WHERE task_id = ? AND resolved_at IS NULL
                """,
                taskId) > 0;
    }

    public List<RecordListRow> findRecords(long entityId, int limit, Long cursor, String status,
                                           Map<String, String> attributeFilters) {
        StringBuilder sql = new StringBuilder("""
                SELECT r.id, r.golden_key, r.status, current.version, current.entity_version_id,
                       current.valid_from, current.value
                FROM record r
                JOIN record_version current
                  ON current.id = r.current_version_id AND current.entity_id = r.entity_id
                WHERE r.entity_id = ?
                  AND current.status = 'current'
                  AND current.workflow_status = 'approved'
                  AND current.cancelled_at IS NULL
                """);
        List<Object> args = new ArrayList<>();
        args.add(entityId);
        if (cursor != null) {
            sql.append(" AND r.id > ?");
            args.add(cursor);
        }
        if (status != null) {
            sql.append(" AND r.status = ?");
            args.add(status);
        }
        for (var filter : new TreeMap<>(attributeFilters).entrySet()) {
            String code = jsonAttribute(filter.getKey());
            sql.append(" AND current.value->>'").append(code).append("' = ?");
            args.add(filter.getValue());
        }
        sql.append(" ORDER BY r.id ASC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), (rs, n) -> new RecordListRow(
                rs.getLong("id"), rs.getString("golden_key"), rs.getString("status"),
                rs.getInt("version"), rs.getLong("entity_version_id"),
                ApiDates.iso(rs.getString("valid_from")), rs.getString("value")), args.toArray());
    }

    public List<VersionHistoryRow> findVersionHistory(long entityId, long recordId) {
        return jdbc.query(
                """
                SELECT version, entity_version_id, valid_from, valid_to, author, change_reason, value,
                       workflow_status, cancelled_at, status
                FROM record_version
                WHERE entity_id = ? AND record_id = ?
                  AND workflow_status = 'approved'
                ORDER BY version DESC
                """,
                (rs, n) -> new VersionHistoryRow(
                        rs.getInt("version"), rs.getLong("entity_version_id"),
                        ApiDates.iso(rs.getString("valid_from")), ApiDates.iso(rs.getString("valid_to")),
                        rs.getString("author"), rs.getString("change_reason"), rs.getString("value"),
                        rs.getString("workflow_status"), ApiDates.iso(rs.getString("cancelled_at")),
                        rs.getString("status")),
                entityId, recordId);
    }

    public List<ExportVersionRow> findVersionHistoryForExport(long entityId, long recordId) {
        return jdbc.query(
                """
                SELECT version, entity_version_id, valid_from, valid_to, author, change_reason,
                       created_at, value
                FROM record_version
                WHERE entity_id = ? AND record_id = ?
                  AND workflow_status = 'approved'
                  AND cancelled_at IS NULL
                ORDER BY version ASC
                """,
                (rs, n) -> new ExportVersionRow(
                        rs.getInt("version"), rs.getLong("entity_version_id"),
                        ApiDates.iso(rs.getString("valid_from")), ApiDates.iso(rs.getString("valid_to")),
                        rs.getString("author"), rs.getString("change_reason"),
                        ApiDates.iso(rs.getString("created_at")), rs.getString("value")),
                entityId, recordId);
    }

    public List<DqRecordRow> findRecordsForDq(long entityId, int limit, Long cursor,
                                             boolean includeArchived) {
        StringBuilder sql = new StringBuilder("""
                SELECT r.id, r.golden_key, r.status, r.updated_at, current.version,
                       current.entity_version_id, current.value
                FROM record r
                JOIN record_version current
                  ON current.id = r.current_version_id AND current.entity_id = r.entity_id
                WHERE r.entity_id = ?
                  AND current.status = 'current'
                  AND current.workflow_status = 'approved'
                  AND current.cancelled_at IS NULL
                """);
        List<Object> args = new ArrayList<>();
        args.add(entityId);
        if (cursor != null) {
            sql.append(" AND r.id > ?");
            args.add(cursor);
        }
        if (!includeArchived) {
            sql.append(" AND r.status <> 'archived'");
        }
        sql.append(" ORDER BY r.id ASC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(), (rs, n) -> new DqRecordRow(
                rs.getLong("id"), rs.getString("golden_key"), rs.getString("status"),
                rs.getInt("version"), rs.getLong("entity_version_id"), rs.getString("value"),
                rs.getObject("updated_at", java.time.OffsetDateTime.class)), args.toArray());
    }

    public Optional<RecordRow> findByGoldenKey(long entityId, String goldenKey) {
        List<RecordRow> rows = jdbc.query(
                "SELECT * FROM record WHERE entity_id = ? AND golden_key = ?",
                RECORD_MAPPER, entityId, goldenKey);
        return rows.stream().findFirst();
    }

    public Optional<RecordRow> findByGoldenKeyForUpdate(long entityId, String goldenKey) {
        List<RecordRow> rows = jdbc.query(
                "SELECT * FROM record WHERE entity_id = ? AND golden_key = ? FOR UPDATE",
                RECORD_MAPPER, entityId, goldenKey);
        return rows.stream().findFirst();
    }

    /**
     * Держатели значения ключевого атрибута среди живых версий:
     * current-версия и approved-плановые будущие версии (ещё не активированные).
     * Исторические/expired версии не учитываются.
     */
    public List<KeyHolder> findLiveKeyHolders(long entityId, String attributeCode, String value) {
        String code = jsonAttribute(attributeCode);
        return jdbc.query(
                """
                SELECT r.golden_key, r.status AS record_status, rv.version, rv.status
                FROM record r
                JOIN record_version current
                  ON current.id = r.current_version_id AND current.entity_id = r.entity_id
                JOIN record_version rv
                  ON rv.record_id = r.id AND rv.entity_id = r.entity_id
                WHERE r.entity_id = ?
                  AND r.status = 'active'
                  AND rv.workflow_status = 'approved'
                  AND rv.cancelled_at IS NULL
                  AND rv.status IN ('current', 'planned')
                  AND (rv.id = current.id OR rv.version > current.version)
                  AND rv.value->>'%s' = ?
                ORDER BY (rv.status = 'current') DESC, rv.version DESC
                """.formatted(code),
                (rs, n) -> new KeyHolder(rs.getString("golden_key"), rs.getInt("version"),
                        "current".equals(rs.getString("status")), rs.getString("record_status")),
                entityId, value);
    }

    /** Текущий держатель match-ключа среди архивных записей для очереди PENDING. */
    public List<KeyHolder> findArchivedKeyHolders(long entityId, String attributeCode, String value) {
        String code = jsonAttribute(attributeCode);
        return jdbc.query(
                """
                SELECT r.golden_key, r.status AS record_status, rv.version, rv.status
                FROM record r
                JOIN record_version rv
                  ON rv.id = r.current_version_id AND rv.entity_id = r.entity_id
                WHERE r.entity_id = ?
                  AND r.status = 'archived'
                  AND rv.workflow_status = 'approved'
                  AND rv.cancelled_at IS NULL
                  AND rv.status = 'current'
                  AND rv.value->>'%s' = ?
                ORDER BY rv.version DESC
                """.formatted(code),
                (rs, n) -> new KeyHolder(rs.getString("golden_key"), rs.getInt("version"),
                        true, rs.getString("record_status")),
                entityId, value);
    }

    /** Блокировка ключа матчинга/уникальности для сериализации create/update. */
    public void lockKey(long entityId, String attributeCode, String value) {
        String entity = String.valueOf(entityId);
        String key = "match|" + entity.length() + ":" + entity
                + "|" + attributeCode.length() + ":" + attributeCode
                + "|" + value.length() + ":" + value;
        jdbc.queryForObject(
                "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", Object.class, key);
    }

    private String jsonAttribute(String code) {
        if (code == null || !code.matches("^[a-z][a-z0-9_]{0,49}$")) {
            throw new IllegalArgumentException("некорректный код атрибута для JSON-фильтра: " + code);
        }
        return code;
    }

    public Optional<VersionRow> findVersionById(long entityId, long versionId) {
        List<VersionRow> rows = jdbc.query(
                "SELECT * FROM record_version WHERE id = ? AND entity_id = ?",
                VERSION_MAPPER, versionId, entityId);
        return rows.stream().findFirst();
    }

    public Optional<VersionRow> findCurrentVersion(RecordRow record) {
        if (record.currentVersionId() == null) {
            return Optional.empty();
        }
        return findVersionById(record.entityId(), record.currentVersionId());
    }

    /** As-of чтение (ADR-006): версия, действовавшая на момент времени. */
    public Optional<VersionRow> findVersionAsOf(RecordRow record, String asOfTimestamp) {
        List<VersionRow> rows = jdbc.query(
                """
                SELECT * FROM record_version
                WHERE record_id = ? AND entity_id = ?
                  AND workflow_status = 'approved'
                  AND cancelled_at IS NULL
                  AND status IN ('planned', 'current', 'expired')
                  AND valid_from <= ?::timestamptz AND valid_to > ?::timestamptz
                ORDER BY version DESC
                LIMIT 1
                """,
                VERSION_MAPPER, record.id(), record.entityId(), asOfTimestamp, asOfTimestamp);
        return rows.stream().findFirst();
    }
}
