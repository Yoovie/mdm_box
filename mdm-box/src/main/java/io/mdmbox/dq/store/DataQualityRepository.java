package io.mdmbox.dq.store;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class DataQualityRepository {

    public record RuleRow(long id, String code, String name, String entityCode, String attributeCode,
                          String ruleType, String severity, String params, String description,
                          String status, OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    public record RunRow(UUID id, String entityCode, String status, OffsetDateTime startedAt,
                         OffsetDateTime finishedAt, int recordsChecked, int rulesChecked,
                         int findings, int errors, String errorMessage) {}

    public record FindingRow(long id, UUID runId, String ruleCode, String ruleName, String severity,
                             String entityCode, String goldenKey, String attributeCode,
                             String message, OffsetDateTime createdAt) {}

    public record FindingInput(String ruleCode, String ruleName, String severity, String entityCode,
                               String goldenKey, String attributeCode, String message) {}

    private static final String RULE_COLUMNS = """
            id, code, name, entity_code, attribute_code, rule_type, severity, params,
            description, status, created_at, updated_at
            """;

    private static final String RUN_COLUMNS = """
            id, entity_code, status, started_at, finished_at, records_checked, rules_checked,
            findings, errors, error_message
            """;

    private final JdbcTemplate jdbc;

    public DataQualityRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<RuleRow> findRules(String entityCode, String status) {
        StringBuilder sql = new StringBuilder("SELECT " + RULE_COLUMNS + " FROM dq_rule WHERE 1 = 1");
        java.util.List<Object> args = new java.util.ArrayList<>();
        if (entityCode != null && !entityCode.isBlank()) {
            sql.append(" AND entity_code = ?");
            args.add(entityCode);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        sql.append(" ORDER BY entity_code, code");
        return jdbc.query(sql.toString(), (rs, n) -> rule(rs), args.toArray());
    }

    public Optional<RuleRow> findRuleByCode(String code) {
        return jdbc.query("SELECT " + RULE_COLUMNS + " FROM dq_rule WHERE code = ?",
                (rs, n) -> rule(rs), code).stream().findFirst();
    }

    public long insertRule(String code, String name, String entityCode, String attributeCode,
                           String ruleType, String severity, String params, String description) {
        Long id = jdbc.queryForObject("""
                INSERT INTO dq_rule (code, name, entity_code, attribute_code, rule_type,
                                     severity, params, description)
                VALUES (?, ?, ?, ?, ?, ?, ?::jsonb, ?)
                RETURNING id
                """, Long.class, code, name, entityCode, attributeCode, ruleType, severity,
                params, description);
        return id == null ? 0 : id;
    }

    public void updateRule(long id, String name, String attributeCode, String ruleType,
                           String severity, String params, String description, String status) {
        jdbc.update("""
                UPDATE dq_rule
                SET name = ?, attribute_code = ?, rule_type = ?, severity = ?,
                    params = ?::jsonb, description = ?, status = ?, updated_at = now()
                WHERE id = ?
                """, name, attributeCode, ruleType, severity, params, description, status, id);
    }

    public void archiveRule(long id) {
        jdbc.update("UPDATE dq_rule SET status = 'archived', updated_at = now() WHERE id = ?", id);
    }

    public UUID insertRun(String entityCode) {
        return jdbc.queryForObject(
                "INSERT INTO dq_run (entity_code) VALUES (?) RETURNING id", UUID.class, entityCode);
    }

    /** Помечает зависшие запуски, оставшиеся в running после падения/перезапуска сервиса. */
    public int failRunningRuns(String errorMessage) {
        return jdbc.update(
                """
                UPDATE dq_run
                SET status = 'failed',
                    finished_at = now(),
                    error_message = ?
                WHERE status = 'running'
                """,
                errorMessage);
    }

    public void finishRun(UUID runId, String status, int recordsChecked, int rulesChecked,
                          int findings, int errors, String errorMessage) {
        jdbc.update("""
                UPDATE dq_run
                SET status = ?, finished_at = now(), records_checked = ?, rules_checked = ?,
                    findings = ?, errors = ?, error_message = ?
                WHERE id = ?
                """, status, recordsChecked, rulesChecked, findings, errors, errorMessage, runId);
    }

    public void insertFindings(UUID runId, List<FindingInput> findings) {
        if (findings.isEmpty()) {
            return;
        }
        jdbc.batchUpdate("""
                INSERT INTO dq_finding (run_id, rule_code, rule_name, severity, entity_code,
                                        golden_key, attribute_code, message)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """, findings, 200, (ps, finding) -> {
            ps.setObject(1, runId);
            ps.setString(2, finding.ruleCode());
            ps.setString(3, finding.ruleName());
            ps.setString(4, finding.severity());
            ps.setString(5, finding.entityCode());
            ps.setString(6, finding.goldenKey());
            ps.setString(7, finding.attributeCode());
            ps.setString(8, finding.message());
        });
    }

    public List<RunRow> findRuns(String entityCode, int limit) {
        StringBuilder sql = new StringBuilder("SELECT " + RUN_COLUMNS + " FROM dq_run WHERE 1 = 1");
        java.util.List<Object> args = new java.util.ArrayList<>();
        if (entityCode != null && !entityCode.isBlank()) {
            sql.append(" AND entity_code = ?");
            args.add(entityCode);
        }
        sql.append(" ORDER BY started_at DESC LIMIT ?");
        args.add(Math.max(1, Math.min(limit, 100)));
        return jdbc.query(sql.toString(), (rs, n) -> run(rs), args.toArray());
    }

    public Optional<RunRow> findRun(UUID id) {
        return jdbc.query("SELECT " + RUN_COLUMNS + " FROM dq_run WHERE id = ?",
                (rs, n) -> run(rs), id).stream().findFirst();
    }

    public List<FindingRow> findFindings(UUID runId, Long cursor, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, run_id, rule_code, rule_name, severity, entity_code, golden_key,
                       attribute_code, message, created_at
                FROM dq_finding
                WHERE run_id = ?
                """);
        java.util.List<Object> args = new java.util.ArrayList<>();
        args.add(runId);
        if (cursor != null) {
            sql.append(" AND id > ?");
            args.add(cursor);
        }
        sql.append(" ORDER BY id ASC LIMIT ?");
        args.add(Math.max(1, Math.min(limit, 501)));
        return jdbc.query(sql.toString(), (rs, n) -> new FindingRow(
                rs.getLong("id"), rs.getObject("run_id", UUID.class),
                rs.getString("rule_code"), rs.getString("rule_name"),
                rs.getString("severity"), rs.getString("entity_code"),
                rs.getString("golden_key"), rs.getString("attribute_code"),
                rs.getString("message"), rs.getObject("created_at", OffsetDateTime.class)),
                args.toArray());
    }

    private RuleRow rule(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new RuleRow(rs.getLong("id"), rs.getString("code"), rs.getString("name"),
                rs.getString("entity_code"), rs.getString("attribute_code"),
                rs.getString("rule_type"), rs.getString("severity"), rs.getString("params"),
                rs.getString("description"), rs.getString("status"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("updated_at", OffsetDateTime.class));
    }

    private RunRow run(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new RunRow(rs.getObject("id", UUID.class), rs.getString("entity_code"),
                rs.getString("status"), rs.getObject("started_at", OffsetDateTime.class),
                rs.getObject("finished_at", OffsetDateTime.class),
                rs.getInt("records_checked"), rs.getInt("rules_checked"),
                rs.getInt("findings"), rs.getInt("errors"), rs.getString("error_message"));
    }
}
