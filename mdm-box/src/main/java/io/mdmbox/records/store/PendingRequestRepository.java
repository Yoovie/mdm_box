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
 * Очередь create-request, ожидающих решения data steward:
 * конфликт ключа с архивной записью (archived_key) или с planned-версией (planned_key).
 */
@Repository
public class PendingRequestRepository {

    public record PendingRequestRow(UUID id, String requestSourceSystem, String requestId,
                                    String entityCode, String attributes,
                                    String matchedGoldenKey, String matchedAttributeCode,
                                    String conflictType, String status, String resolution,
                                    String resultGoldenKey, String author, String reason,
                                    OffsetDateTime createdAt, OffsetDateTime resolvedAt) {}

    private static final RowMapper<PendingRequestRow> MAPPER = (rs, n) -> new PendingRequestRow(
            rs.getObject("id", UUID.class),
            rs.getString("request_source_system"),
            rs.getString("request_id"),
            rs.getString("entity_code"),
            rs.getString("attributes"),
            rs.getString("matched_golden_key"),
            rs.getString("matched_attribute_code"),
            rs.getString("conflict_type"),
            rs.getString("status"),
            rs.getString("resolution"),
            rs.getString("result_golden_key"),
            rs.getString("author"),
            rs.getString("reason"),
            rs.getObject("created_at", OffsetDateTime.class),
            rs.getObject("resolved_at", OffsetDateTime.class));

    private final JdbcTemplate jdbc;

    public PendingRequestRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<PendingRequestRow> list(String status, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT id, request_source_system, request_id, entity_code, attributes::text AS attributes,
                       matched_golden_key, matched_attribute_code, conflict_type, status, resolution,
                       result_golden_key, author, reason, created_at, resolved_at
                FROM create_pending_request
                WHERE 1 = 1
                """);
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) {
            sql.append(" AND status = ?");
            args.add(status);
        }
        sql.append(" ORDER BY created_at ASC, id ASC LIMIT ?");
        args.add(Math.max(1, Math.min(limit, 200)));
        return jdbc.query(sql.toString(), MAPPER, args.toArray());
    }

    public Optional<PendingRequestRow> find(UUID id) {
        return jdbc.query("""
                SELECT id, request_source_system, request_id, entity_code, attributes::text AS attributes,
                       matched_golden_key, matched_attribute_code, conflict_type, status, resolution,
                       result_golden_key, author, reason, created_at, resolved_at
                FROM create_pending_request
                WHERE id = ?
                """, MAPPER, id).stream().findFirst();
    }

    public boolean resolve(UUID id, String status, String resolution, String resultGoldenKey,
                           String author, String reason) {
        return jdbc.update(
                """
                UPDATE create_pending_request
                SET status = ?, resolution = ?, result_golden_key = ?,
                    author = ?, reason = ?, resolved_at = now()
                WHERE id = ? AND status = 'pending'
                """,
                status, resolution, resultGoldenKey, author, reason, id) > 0;
    }
}
