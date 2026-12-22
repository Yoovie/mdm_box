package io.mdmbox.records.service;

import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Журнал массовых изменений записей через CSV (update / deactivate).
 * Обеспечивает идемпотентность повторной загрузки файла и сериализацию
 * параллельных запросов с одним request_id.
 */
final class CsvRequestLog {

    record Entry(String result, String goldenKey, Integer version, List<String> errors) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    CsvRequestLog(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    void lock(String namespace, String... parts) {
        StringBuilder key = new StringBuilder(namespace);
        for (String part : parts) {
            key.append('|').append(part.length()).append(':').append(part);
        }
        // Advisory lock живёт до конца транзакции строки.
        jdbc.queryForObject(
                "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", Object.class, key.toString());
    }

    Entry find(String operation, String requestSourceSystem, String requestId, String entityCode) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                SELECT result, golden_key, record_version, errors
                FROM record_change_request_log
                WHERE operation = ? AND request_source_system = ?
                  AND request_id = ? AND entity_code = ?
                """,
                operation, requestSourceSystem, requestId, entityCode);
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> row = rows.get(0);
        List<String> errors = null;
        if (row.get("errors") != null) {
            try {
                errors = mapper.readValue(row.get("errors").toString(),
                        mapper.getTypeFactory().constructCollectionType(List.class, String.class));
            } catch (Exception e) {
                throw new IllegalStateException("битый лог CSV-изменения: " + e.getMessage(), e);
            }
        }
        Object version = row.get("record_version");
        return new Entry((String) row.get("result"), (String) row.get("golden_key"),
                version == null ? null : ((Number) version).intValue(), errors);
    }

    void log(String operation, String requestSourceSystem, String requestId, String entityCode,
             String goldenKey, String result, Integer version, List<String> errors) {
        try {
            jdbc.update("""
                    INSERT INTO record_change_request_log (operation, request_source_system,
                                                           request_id, entity_code,
                                                           golden_key, result,
                                                           record_version, errors)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?::jsonb)
                    """,
                    operation, requestSourceSystem, requestId, entityCode, goldenKey, result,
                    version, errors == null ? null : mapper.writeValueAsString(errors));
        } catch (Exception e) {
            throw new IllegalStateException("не удалось записать лог CSV-изменения: "
                    + e.getMessage(), e);
        }
    }
}
