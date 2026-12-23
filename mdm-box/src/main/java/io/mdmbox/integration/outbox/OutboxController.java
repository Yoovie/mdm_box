package io.mdmbox.integration.outbox;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;
import io.mdmbox.records.service.AttributeMasker;

@RestController
public class OutboxController {

    public record OutboxEventView(String message_id, String event_type, String entity_type,
                                  String entity_key, Integer record_version, int entity_version,
                                  String source_system, String correlation_id, int schema_version,
                                  JsonNode payload, OffsetDateTime occurred_at,
                                  OffsetDateTime published_at) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final MetamodelRepository metamodel;
    private final AttributeMasker masker;

    public OutboxController(JdbcTemplate jdbc, ObjectMapper mapper,
                            MetamodelRepository metamodel, AttributeMasker masker) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.metamodel = metamodel;
        this.masker = masker;
    }

    @GetMapping("/api/outbox")
    public List<OutboxEventView> list(@RequestParam(required = false) String entity,
                                      @RequestParam(defaultValue = "100") int limit) {
        int effectiveLimit = Math.max(1, Math.min(limit, 500));
        boolean filterByEntity = entity != null && !entity.isBlank();
        String sql = """
                SELECT message_id, event_type, entity_type, entity_key, record_version,
                       entity_version, source_system, correlation_id, schema_version, payload,
                       occurred_at, published_at
                FROM outbox_event
                """ + (filterByEntity ? "WHERE entity_type = ? " : "")
                + "ORDER BY occurred_at DESC LIMIT ?";
        List<Object> args = new ArrayList<>();
        if (filterByEntity) {
            args.add(entity);
        }
        args.add(effectiveLimit);
        Map<String, Optional<List<AttributeRow>>> schemas = new HashMap<>();
        return jdbc.query(sql, (rs, n) -> {
            String entityType = rs.getString("entity_type");
            int entityVersion = rs.getInt("entity_version");
            return new OutboxEventView(
                    rs.getString("message_id"), rs.getString("event_type"), entityType,
                    rs.getString("entity_key"), rs.getObject("record_version", Integer.class),
                    entityVersion, rs.getString("source_system"),
                    rs.getString("correlation_id"), rs.getInt("schema_version"),
                    maskedPayload(payload(rs.getString("payload")), entityType, entityVersion, schemas),
                    rs.getObject("occurred_at", OffsetDateTime.class),
                    rs.getObject("published_at", OffsetDateTime.class));
        }, args.toArray());
    }

    private JsonNode payload(String value) {
        try {
            return mapper.readTree(value);
        } catch (Exception e) {
            throw new ApiException("битый jsonb в outbox_event");
        }
    }

    private JsonNode maskedPayload(JsonNode payload, String entityType, int entityVersion,
                                   Map<String, Optional<List<AttributeRow>>> schemas) {
        if (payload == null || !payload.isObject() || !payload.has("attributes")) {
            return payload;
        }
        JsonNode attributes = payload.get("attributes");
        if (attributes == null || attributes.isNull()) {
            return payload;
        }
        ObjectNode result = ((ObjectNode) payload).deepCopy();
        Optional<List<AttributeRow>> schema = schemas.computeIfAbsent(
                entityType + "#" + entityVersion,
                key -> metamodel.findVersionId(entityType, entityVersion).map(metamodel::attributesOf));
        if (schema.isEmpty() || !attributes.isObject()) {
            result.putNull("attributes");
            return result;
        }
        result.set("attributes", masker.mask(attributes, schema.get()));
        return result;
    }
}
