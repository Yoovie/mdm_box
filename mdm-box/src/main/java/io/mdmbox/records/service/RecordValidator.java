package io.mdmbox.records.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;
import io.mdmbox.records.store.RecordRepository;

@Component
public class RecordValidator {

    private final ObjectMapper mapper;
    private final MetamodelRepository metamodel;
    private final RecordRepository records;

    public RecordValidator(ObjectMapper mapper, MetamodelRepository metamodel, RecordRepository records) {
        this.mapper = mapper;
        this.metamodel = metamodel;
        this.records = records;
    }

    public List<String> validate(List<AttributeRow> schema, Map<String, Object> attributes) {
        List<String> errors = new ArrayList<>();
        if (attributes == null) {
            errors.add("attributes не переданы");
            return errors;
        }
        JsonNode object = mapper.valueToTree(attributes);
        validateObject(schema.stream().map(this::field).toList(), object, "", errors, new HashSet<>());
        return errors;
    }

    private void validateObject(List<FieldSpec> fields, JsonNode object, String path,
                                List<String> errors, Set<String> visiting) {
        Set<String> knownFields = fields.stream().map(FieldSpec::code).collect(Collectors.toSet());
        List<String> suppliedFields = new ArrayList<>();
        object.fieldNames().forEachRemaining(suppliedFields::add);
        suppliedFields.stream().filter(code -> !knownFields.contains(code)).sorted().forEach(code -> {
            if (path.isEmpty()) {
                errors.add("неизвестный атрибут: " + code);
            } else {
                errors.add("атрибут " + path + ": неизвестное поле: " + code);
            }
        });
        for (FieldSpec field : fields) {
            JsonNode value = object.get(field.code());
            String fieldPath = path.isEmpty() ? field.code() : path + "." + field.code();
            if (value == null || value.isNull()) {
                if (field.required()) {
                    errors.add(path.isEmpty()
                            ? "обязательный атрибут отсутствует: " + field.code()
                            : "атрибут " + path + ": обязательное поле отсутствует: " + field.code());
                }
                continue;
            }
            validateValue(field, value, fieldPath, errors, visiting);
        }
    }

    private void validateValue(FieldSpec field, JsonNode value, String path,
                               List<String> errors, Set<String> visiting) {
        if (field.multiple()) {
            if (!value.isArray()) {
                errors.add("атрибут " + path + ": значение должно быть JSON-массивом");
                return;
            }
            for (int i = 0; i < value.size(); i++) {
                validateSingleValue(field, value.get(i), path + "[" + i + "]", errors, visiting);
            }
            return;
        }
        if (value.isArray()) {
            errors.add("атрибут " + path + ": массив запрещён для немножественного атрибута");
            return;
        }
        validateSingleValue(field, value, path, errors, visiting);
    }

    private void validateSingleValue(FieldSpec field, JsonNode value, String path,
                                     List<String> errors, Set<String> visiting) {
        boolean ok = switch (field.dataType()) {
            case "string", "date", "timestamp" -> value.isTextual();
            case "integer" -> value.isIntegralNumber();
            case "decimal" -> value.isNumber();
            case "boolean" -> value.isBoolean();
            case "enum" -> value.isTextual() && enumAllows(field, value.asText());
            case "ref" -> value.isTextual();
            case "composed" -> value.isObject();
            default -> false;
        };
        if (!ok) {
            errors.add("атрибут %s: значение не соответствует типу %s"
                    .formatted(path, field.dataType()));
            return;
        }
        validateRegex(field, value, path, errors);
        if ("ref".equals(field.dataType())) {
            validateReference(field, value.asText(), path, errors);
        }
        if ("composed".equals(field.dataType())) {
            validateComposed(field, value, path, errors, visiting);
        }
    }

    private void validateReference(FieldSpec field, String goldenKey, String path, List<String> errors) {
        JsonNode targets;
        try {
            targets = mapper.readTree(field.refTargets());
            if (!targets.isArray()) {
                throw new IllegalArgumentException();
            }
        } catch (Exception e) {
            errors.add("атрибут " + path + ": битый ref_targets");
            return;
        }

        List<String> allowed = new ArrayList<>();
        MetamodelRepository.EntityRow matchedTarget = null;
        for (JsonNode target : targets) {
            String entityCode = target.asText();
            allowed.add(entityCode);
            var entity = metamodel.findEntityByCode(entityCode);
            if (entity.isPresent() && goldenKey.startsWith(entity.orElseThrow().keyPrefix() + "-")) {
                matchedTarget = entity.orElseThrow();
                break;
            }
        }
        if (matchedTarget == null) {
            errors.add("ссылка '%s' не соответствует ref_targets атрибута '%s' (разрешены: %s)"
                    .formatted(goldenKey, path, String.join(", ", allowed)));
            return;
        }
        if (records.findByGoldenKey(matchedTarget.id(), goldenKey).isEmpty()) {
            errors.add("ссылка '%s' указывает на несуществующую запись %s".formatted(path, goldenKey));
        }
    }

    private void validateComposed(FieldSpec field, JsonNode value, String path,
                                  List<String> errors, Set<String> visiting) {
        String type = field.composedType();
        if (!visiting.add(type)) {
            errors.add("атрибут " + path + ": циклическая ссылка composed_type " + type);
            return;
        }
        try {
            var composedType = metamodel.findComposedType(type);
            if (composedType.isEmpty()) {
                errors.add("атрибут " + path + ": не найден composed_type " + type);
                return;
            }
            JsonNode fields = mapper.readTree(composedType.orElseThrow().fields());
            if (!fields.isArray()) {
                errors.add("атрибут " + path + ": битый composed_type " + type);
                return;
            }
            List<FieldSpec> nestedFields = new ArrayList<>();
            for (JsonNode nested : fields) {
                nestedFields.add(field(nested));
            }
            validateObject(nestedFields, value, path, errors, visiting);
        } catch (Exception e) {
            errors.add("атрибут " + path + ": битый composed_type " + type);
        } finally {
            visiting.remove(type);
        }
    }

    private void validateRegex(FieldSpec field, JsonNode value, String path, List<String> errors) {
        if (!value.isTextual() || field.validation() == null) {
            return;
        }
        try {
            JsonNode regex = mapper.readTree(field.validation()).get("regex");
            if (regex != null && !Pattern.matches(regex.asText(), value.asText())) {
                errors.add("атрибут %s: не проходит regex %s".formatted(path, regex.asText()));
            }
        } catch (Exception e) {
            errors.add("атрибут " + path + ": битое правило validation");
        }
    }

    private boolean enumAllows(FieldSpec field, String value) {
        String options = field.enumOptions();
        if ((options == null || options.isBlank()) && field.enumType() != null && !field.enumType().isBlank()) {
            options = metamodel.findEnumType(field.enumType())
                    .orElseThrow(() -> new ApiException("не найден enum_type " + field.enumType()))
                    .options();
        }
        try {
            for (JsonNode option : mapper.readTree(options)) {
                if (option.asText().equals(value)) {
                    return true;
                }
            }
        } catch (Exception e) {
            throw new ApiException("битый enum_options у атрибута " + field.code());
        }
        return false;
    }

    private FieldSpec field(AttributeRow attribute) {
        return new FieldSpec(attribute.code(), attribute.dataType(), attribute.required(),
                attribute.multiple(), attribute.refTargets(), attribute.enumOptions(), attribute.enumType(),
                attribute.composedType(), attribute.validation());
    }

    private FieldSpec field(JsonNode field) {
        return new FieldSpec(field.path("code").asText(), field.path("data_type").asText(),
                field.path("required").asBoolean(), field.path("multiple").asBoolean(),
                json(field.get("ref_targets")), json(field.get("enum_options")), json(field.get("enum_type")),
                json(field.get("composed_type")), json(field.get("validation")));
    }

    private String json(JsonNode value) {
        if (value == null || value.isNull()) {
            return null;
        }
        return value.isTextual() ? value.asText() : value.toString();
    }

    private record FieldSpec(String code, String dataType, boolean required, boolean multiple,
                             String refTargets, String enumOptions, String enumType, String composedType, String validation) {}
}
