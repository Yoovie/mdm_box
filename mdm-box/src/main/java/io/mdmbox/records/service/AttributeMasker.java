package io.mdmbox.records.service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;

import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;

/**
 * Применяет политику маскирования метамодели к атрибутам записи при чтении.
 * Маскирование является только выходным: в БД и в outbox значения остаются полными.
 */
@Service
public class AttributeMasker {

    public static final String MASK = "***";

    private final ObjectMapper mapper;

    public AttributeMasker(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public JsonNode mask(JsonNode attributes, List<AttributeRow> schema) {
        if (attributes == null || !attributes.isObject() || schema == null || schema.isEmpty()) {
            return attributes;
        }
        ObjectNode masked = ((ObjectNode) attributes).deepCopy();
        for (AttributeRow attribute : schema) {
            String policy = attribute.maskingPolicy();
            if (policy == null || "none".equals(policy) || !masked.has(attribute.code())) {
                continue;
            }
            if ("full".equals(policy)) {
                masked.set(attribute.code(), TextNode.valueOf(MASK));
            } else if ("partial".equals(policy)) {
                masked.set(attribute.code(),
                        maskPartial(masked.get(attribute.code()), maskingFields(attribute.maskingFields())));
            }
        }
        return masked;
    }

    private JsonNode maskPartial(JsonNode value, Set<String> fields) {
        if (value == null || fields.isEmpty()) {
            return value;
        }
        if (value.isArray()) {
            ArrayNode copy = mapper.createArrayNode();
            for (JsonNode item : value) {
                copy.add(item.isObject() ? maskObject(item, fields) : item);
            }
            return copy;
        }
        return value.isObject() ? maskObject(value, fields) : value;
    }

    private JsonNode maskObject(JsonNode value, Set<String> fields) {
        ObjectNode copy = ((ObjectNode) value).deepCopy();
        for (String field : fields) {
            if (copy.has(field)) {
                copy.set(field, TextNode.valueOf(MASK));
            }
        }
        return copy;
    }

    private Set<String> maskingFields(String json) {
        if (json == null || json.isBlank()) {
            return Set.of();
        }
        try {
            return new HashSet<>(mapper.readValue(json, new TypeReference<List<String>>() {}));
        } catch (Exception e) {
            return Set.of();
        }
    }
}
