package io.mdmbox.records.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;

@Component
public class RecordValidator {

    private final ObjectMapper mapper;

    public RecordValidator(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public List<String> validate(List<AttributeRow> schema, Map<String, Object> attributes) {
        List<String> errors = new ArrayList<>();
        if (attributes == null) {
            errors.add("attributes не переданы");
            return errors;
        }
        Set<String> knownAttributes = schema.stream()
                .map(AttributeRow::code)
                .collect(Collectors.toSet());
        attributes.keySet().stream()
                .filter(code -> !knownAttributes.contains(code))
                .sorted()
                .forEach(code -> errors.add("неизвестный атрибут: " + code));
        for (AttributeRow attr : schema) {
            Object value = attributes.get(attr.code());
            if (value == null) {
                if (attr.required()) {
                    errors.add("обязательный атрибут отсутствует: " + attr.code());
                }
                continue;
            }
            validateType(attr, value, errors);
        }
        return errors;
    }

    private void validateType(AttributeRow attr, Object value, List<String> errors) {
        JsonNode node = mapper.valueToTree(value);
        boolean ok = switch (attr.dataType()) {
            case "string", "date", "timestamp" -> node.isTextual();
            case "integer" -> node.isIntegralNumber();
            case "decimal" -> node.isNumber();
            case "boolean" -> node.isBoolean();
            case "enum" -> node.isTextual() && enumAllows(attr, node.asText());
            case "ref" -> node.isTextual();
            case "composed" -> node.isObject();
            default -> false;
        };
        if (!ok) {
            errors.add("атрибут %s: значение не соответствует типу %s"
                    .formatted(attr.code(), attr.dataType()));
            return;
        }
        if (node.isTextual() && attr.validation() != null) {
            try {
                JsonNode validation = mapper.readTree(attr.validation());
                JsonNode regex = validation.get("regex");
                if (regex != null && !Pattern.matches(regex.asText(), node.asText())) {
                    errors.add("атрибут %s: не проходит regex %s"
                            .formatted(attr.code(), regex.asText()));
                }
            } catch (Exception e) {
                errors.add("атрибут %s: битое правило validation".formatted(attr.code()));
            }
        }
    }

    private boolean enumAllows(AttributeRow attr, String value) {
        try {
            for (JsonNode option : mapper.readTree(attr.enumOptions())) {
                if (option.asText().equals(value)) {
                    return true;
                }
            }
        } catch (Exception e) {
            throw new ApiException("битый enum_options у атрибута " + attr.code());
        }
        return false;
    }
}
