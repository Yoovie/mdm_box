package io.mdmbox.records.store;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * Общая очередь задач data steward (ADR-037).
 * Сейчас используется для проверки DQ-правил после изменения метамодели.
 */
@Repository
public class StewardTaskRepository {

    public record TaskRow(UUID id, String taskType, String entityCode, String attributeCode,
                          String ruleCode, String details, String status, String author,
                          String resolution, String reason, OffsetDateTime createdAt,
                          OffsetDateTime resolvedAt) {}

    private static final String COLUMNS = """
            id, task_type, entity_code, attribute_code, rule_code, details::text AS details,
            status, author, resolution, reason, created_at, resolved_at
            """;

    private static final RowMapper<TaskRow> MAPPER = (rs, n) -> new TaskRow(
            rs.getObject("id", UUID.class),
            rs.getString("task_type"),
            rs.getString("entity_code"),
            rs.getString("attribute_code"),
            rs.getString("rule_code"),
            rs.getString("details"),
            rs.getString("status"),
            rs.getString("author"),
            rs.getString("resolution"),
            rs.getString("reason"),
            rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("resolved_at", OffsetDateTime.class));

    private final JdbcTemplate jdbc;

    public StewardTaskRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public UUID insertDqRuleReview(String entityCode, String attributeCode, String ruleCode,
                                   String details) {
        return jdbc.queryForObject(
                """
                INSERT INTO steward_task (task_type, entity_code, attribute_code, rule_code, details)
                VALUES ('dq_rule_review', ?, ?, ?, ?::jsonb)
                RETURNING id
                """,
                UUID.class, entityCode, attributeCode, ruleCode, details);
    }

    public UUID insertActivationFailedTask(String entityCode, String details) {
        return jdbc.queryForObject(
                """
                INSERT INTO steward_task (task_type, entity_code, details)
                VALUES ('record_activation_failed', ?, ?::jsonb)
                RETURNING id
                """,
                UUID.class, entityCode, details);
    }

    public List<TaskRow> list(String status, String taskType, int limit) {
        StringBuilder sql = new StringBuilder(
                "SELECT " + COLUMNS + " FROM steward_task WHERE 1 = 1");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        if (taskType != null && !taskType.isBlank()) {
            sql.append(" AND task_type = ?");
            args.add(taskType);
        }
        sql.append(" ORDER BY created_at ASC, id ASC LIMIT ?");
        args.add(Math.max(1, Math.min(limit, 200)));
        return jdbc.query(sql.toString(), MAPPER, args.toArray());
    }

    public Optional<TaskRow> find(UUID id) {
        return jdbc.query("SELECT " + COLUMNS + " FROM steward_task WHERE id = ?",
                MAPPER, id).stream().findFirst();
    }

    public boolean resolve(UUID id, String status, String author, String resolution, String reason) {
        return jdbc.update(
                """
                UPDATE steward_task
                SET status = ?, author = ?, resolution = ?, reason = ?, resolved_at = now()
                WHERE id = ? AND status = 'open'
                """,
                status, author, resolution, reason, id) > 0;
    }
}
