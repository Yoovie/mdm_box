package io.mdmbox.records.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;

/**
 * Запрет записи служебного маркера чтения «***» в masked-атрибуты.
 * Само маскирование выполняет AttributeMasker только при чтении;
 * эта проверка защищает БД от записи маски обратно.
 */
@Component
public class ReadMaskGuard {

    private final ObjectMapper mapper;

    public ReadMaskGuard(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public List<String> errors(List<AttributeRow> schema, Map<String, Object> attributes) {
        List<String> errors = new ArrayList<>();
        if (schema == null || attributes == null) {
            return errors;
        }
        for (AttributeRow attribute : schema) {
            String policy = attribute.maskingPolicy();
            if (policy == null || "none".equals(policy) || !attributes.containsKey(attribute.code())) {
                continue;
            }
            Object value = attributes.get(attribute.code());
            boolean bad = "full".equals(policy)
                    ? containsMask(value)
                    : containsMaskAtFields(value, maskingFields(attribute.maskingFields()));
            if (bad) {
                errors.add("значение «***» является маской чтения и не может быть записано "
                        + "в masked-атрибут " + attributeLabel(attribute));
            }
        }
        return errors;
    }

    private boolean containsMask(Object value) {
        if (value instanceof String text) {
            return AttributeMasker.MASK.equals(text);
        }
        if (value instanceof Map<?, ?> map) {
            return map.values().stream().anyMatch(this::containsMask);
        }
        if (value instanceof List<?> list) {
            return list.stream().anyMatch(this::containsMask);
        }
        return false;
    }

    private boolean containsMaskAtFields(Object value, List<String> fields) {
        if (fields.isEmpty()) {
            return false;
        }
        if (value instanceof Map<?, ?> map) {
            for (String field : fields) {
                if (containsMask(map.get(field))) {
                    return true;
                }
            }
            return false;
        }
        if (value instanceof List<?> list) {
            return list.stream().anyMatch(item -> containsMaskAtFields(item, fields));
        }
        return false;
    }

    private List<String> maskingFields(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return mapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception e) {
            return List.of();
        }
    }

    private String attributeLabel(AttributeRow attr) {
        return attr.name() == null || attr.name().isBlank()
                ? attr.code()
                : "«" + attr.name() + "» (" + attr.code() + ")";
    }
}
