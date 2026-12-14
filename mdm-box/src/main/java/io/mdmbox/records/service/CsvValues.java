package io.mdmbox.records.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;

/**
 * Разбор значения ячейки CSV в типизированное значение атрибута.
 * Используется и созданием, и массовым обновлением записей.
 */
final class CsvValues {

    private final ObjectMapper mapper;

    CsvValues(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    Object typedValue(AttributeRow attribute, String value) {
        if (attribute == null) {
            return value;
        }
        if (attribute.multiple()) {
            return typedArray(value);
        }
        try {
            return switch (attribute.dataType()) {
                case "integer" -> Long.valueOf(value);
                case "decimal" -> new BigDecimal(value);
                case "boolean" -> parseBoolean(value);
                case "composed" -> mapper.readValue(value, Map.class);
                default -> value;
            };
        } catch (Exception e) {
            return value;
        }
    }

    /**
     * Множественный атрибут в CSV — JSON-массив в одной ячейке:
     * ["text","other"], [1.5,2.5], ["2026-01-01"], ["a","b"],
     * [{"kind":"work","number":"+74951234567"}].
     * Если ячейка не массив, значение уходит строкой и валидатор вернёт
     * понятную ошибку «значение должно быть JSON-массивом».
     */
    private Object typedArray(String value) {
        JsonNode node;
        try {
            node = mapper.readTree(value);
        } catch (Exception e) {
            return value;
        }
        if (node == null || !node.isArray()) {
            return value;
        }
        List<Object> items = new ArrayList<>();
        for (JsonNode item : node) {
            items.add(mapper.convertValue(item, Object.class));
        }
        return items;
    }

    private Object parseBoolean(String value) {
        if ("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value)) {
            return Boolean.parseBoolean(value);
        }
        return value;
    }
}
