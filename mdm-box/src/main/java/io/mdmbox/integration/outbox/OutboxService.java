package io.mdmbox.integration.outbox;

import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;

/**
 * Outbox (ADR-020): событие пишется в той же транзакции, что и изменение
 * записи. Конверт по ADR-007. Релей в Kafka — итерация 2, контракт таблицы
 * уже зафиксирован (читатель: WHERE published_at IS NULL ORDER BY occurred_at).
 */
@Service
public class OutboxService {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public OutboxService(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public void append(String eventType, String entityType, String entityKey,
                       int entityVersion, String sourceSystem, String correlationId,
                       Map<String, Object> payload) {
        try {
            jdbc.update("""
                    INSERT INTO outbox_event (event_type, entity_type, entity_key,
                                              entity_version, source_system,
                                              correlation_id, payload)
                    VALUES (?, ?, ?, ?, ?, ?, ?::jsonb)
                    """,
                    eventType, entityType, entityKey, entityVersion,
                    sourceSystem, correlationId, mapper.writeValueAsString(payload));
        } catch (Exception e) {
            throw new ApiException("не удалось сериализовать payload outbox: " + e.getMessage());
        }
    }
}
