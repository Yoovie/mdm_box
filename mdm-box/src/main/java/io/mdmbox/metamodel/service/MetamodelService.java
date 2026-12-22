package io.mdmbox.metamodel.service;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.generation.GenerationService;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;
import io.mdmbox.metamodel.store.MetamodelRepository.EntityRow;
import io.mdmbox.metamodel.store.MetamodelRepository.ComposedTypeRow;
import io.mdmbox.metamodel.store.MetamodelRepository.VersionRow;
import io.mdmbox.records.service.StewardTaskService;

/**
 * Операции над метамоделью (ADR-016): создание сущностей, наполнение
 * draft-версий атрибутами, публикация (вместе с генерацией физики, ADR-003).
 */
@Service
public class MetamodelService {

    private static final Pattern ENTITY_CODE = Pattern.compile("^[a-z][a-z0-9_]{0,49}$");
    private static final Pattern KEY_PREFIX = Pattern.compile("^[A-Z]{1,6}$");
    private static final Set<String> DATA_TYPES = Set.of(
            "string", "integer", "decimal", "boolean", "date", "timestamp",
            "enum", "ref", "composed");
    private static final Set<String> MASKING_POLICIES = Set.of("none", "full", "partial");

    private final MetamodelRepository repo;
    private final GenerationService generation;
    private final ObjectMapper mapper;
    private final StewardTaskService stewardTasks;

    public MetamodelService(MetamodelRepository repo, GenerationService generation,
                            ObjectMapper mapper, StewardTaskService stewardTasks) {
        this.repo = repo;
        this.generation = generation;
        this.mapper = mapper;
        this.stewardTasks = stewardTasks;
    }

    @Transactional
    public long createEntity(String code, String name, String kind, String keyPrefix) {
        if (!ENTITY_CODE.matcher(code).matches()) {
            throw new ApiException("code сущности должен быть ^[a-z][a-z0-9_]{0,49}$: " + code);
        }
        if (!KEY_PREFIX.matcher(keyPrefix).matches()) {
            throw new ApiException("key_prefix — 1-6 латинских заглавных букв: " + keyPrefix);
        }
        repo.findEntityByCode(code).ifPresent(e -> {
            throw ApiException.conflict("сущность уже существует: " + code);
        });
        repo.findEntityByKeyPrefix(keyPrefix).ifPresent(e -> {
            throw ApiException.conflict("префикс '" + keyPrefix + "' уже используется сущностью " + e.code());
        });
        repo.findEntityByName(name).ifPresent(e -> {
            throw ApiException.conflict("название уже используется сущностью " + e.code());
        });
        try {
            long entityId = repo.insertEntity(code, name, kind == null ? "flat" : kind, keyPrefix);
            repo.createDraftVersion(entityId); // первая draft-версия — сразу
            return entityId;
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("код, префикс или название сущности уже используются");
        }
    }

    /** Создать следующую draft-версию и скопировать в неё текущую published-схему. */
    @Transactional
    public int createDraft(String entityCode) {
        EntityRow entity = entityOrThrow(entityCode);
        repo.findDraft(entity.id()).ifPresent(d -> {
            throw ApiException.conflict("черновик уже существует: версия " + d.version());
        });
        long versionId = repo.createDraftVersion(entity.id());
        repo.findPublished(entity.id()).ifPresent(published -> {
            for (AttributeRow attribute : repo.attributesOf(published.id())) {
                repo.insertAttribute(versionId, attribute.code(), attribute.name(), attribute.dataType(),
                        attribute.required(), attribute.matchKey(), attribute.uniquePerEntity(),
                        attribute.personalData(), attribute.multiple(), attribute.refTargets(),
                        attribute.enumOptions(), attribute.enumType(), attribute.composedType(), attribute.validation(),
                        attribute.maskingPolicy(), attribute.maskingFields());
            }
        });
        return repo.findDraft(entity.id()).orElseThrow().version();
    }

    /**
     * Сохранить черновую версию целиком: создать её из published (если ещё нет) и
     * привести атрибуты к переданному набору. Все изменения — в одной транзакции,
     * published и superseded не затрагиваются.
     */
    @Transactional
    public int saveDraft(String entityCode, List<AttributeSpec> specs) {
        EntityRow entity = entityOrThrow(entityCode);
        Set<String> codes = new HashSet<>();
        for (AttributeSpec spec : specs) {
            validateSpec(spec);
            if (!codes.add(spec.code())) {
                throw ApiException.conflict("дублирующийся код атрибута: " + spec.code());
            }
        }
        VersionRow draft = repo.findDraft(entity.id()).orElse(null);
        if (draft == null) {
            createDraft(entityCode); // копируем published, остальное — diff ниже
            draft = repo.findDraft(entity.id()).orElseThrow();
        }
        Map<String, AttributeRow> byCode = new HashMap<>();
        for (AttributeRow attribute : repo.attributesOf(draft.id())) {
            byCode.put(attribute.code(), attribute);
        }
        for (String code : byCode.keySet()) {
            if (!codes.contains(code)) {
                repo.deleteAttribute(draft.id(), code);
            }
        }
        for (AttributeSpec spec : specs) {
            if (byCode.containsKey(spec.code())) {
                repo.updateAttribute(draft.id(), spec.code(), spec.name(), spec.dataType(),
                        spec.required(), spec.matchKey(), spec.uniquePerEntity(), spec.personalData(),
                        spec.multiple(), spec.refTargets(), spec.enumOptions(), spec.enumType(), spec.composedType(),
                        spec.validation(), spec.maskingPolicy(), spec.maskingFields());
            } else {
                repo.insertAttribute(draft.id(), spec.code(), spec.name(), spec.dataType(),
                        spec.required(), spec.matchKey(), spec.uniquePerEntity(), spec.personalData(),
                        spec.multiple(), spec.refTargets(), spec.enumOptions(), spec.enumType(), spec.composedType(),
                        spec.validation(), spec.maskingPolicy(), spec.maskingFields());
            }
        }
        return draft.version();
    }

    @Transactional
    public void addAttribute(String entityCode, AttributeSpec spec) {
        EntityRow entity = entityOrThrow(entityCode);
        VersionRow draft = draftOrThrow(entity);
        validateSpec(spec);
        if (repo.attributesOf(draft.id()).stream().anyMatch(attr -> attr.code().equals(spec.code()))) {
            throw ApiException.conflict("атрибут уже существует в draft: " + spec.code());
        }
        try {
            repo.insertAttribute(draft.id(), spec.code(), spec.name(), spec.dataType(),
                    spec.required(), spec.matchKey(), spec.uniquePerEntity(), spec.personalData(),
                    spec.multiple(), spec.refTargets(), spec.enumOptions(), spec.enumType(), spec.composedType(),
                    spec.validation(), spec.maskingPolicy(), spec.maskingFields());
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("атрибут уже существует в draft: " + spec.code());
        }
    }

    @Transactional
    public void updateAttribute(String entityCode, String attrCode, AttributeSpec spec) {
        EntityRow entity = entityOrThrow(entityCode);
        VersionRow draft = draftOrThrow(entity);
        if (!attrCode.equals(spec.code())) {
            throw new ApiException("код атрибута в пути и теле не совпадает");
        }
        validateSpec(spec);
        int updated = repo.updateAttribute(draft.id(), attrCode, spec.name(), spec.dataType(),
                spec.required(), spec.matchKey(), spec.uniquePerEntity(), spec.personalData(),
                spec.multiple(), spec.refTargets(), spec.enumOptions(), spec.enumType(), spec.composedType(),
                spec.validation(), spec.maskingPolicy(), spec.maskingFields());
        if (updated == 0) {
            throw ApiException.notFound("атрибут не найден в draft: " + attrCode);
        }
    }

    @Transactional
    public void deleteAttribute(String entityCode, String attrCode) {
        EntityRow entity = entityOrThrow(entityCode);
        VersionRow draft = draftOrThrow(entity);
        if (repo.deleteAttribute(draft.id(), attrCode) == 0) {
            throw ApiException.notFound("атрибут не найден в draft: " + attrCode);
        }
    }

    @Transactional
    public int deleteDraft(String entityCode) {
        EntityRow entity = entityOrThrow(entityCode);
        VersionRow draft = repo.findDraft(entity.id())
                .orElseThrow(() -> ApiException.notFound("черновая версия не найдена"));
        repo.deleteVersion(draft.id());
        return draft.version();
    }

    public record PublishReport(int publishedVersion, int dqTasksCreated) {}

    /**
     * Публикация: draft -> published, прежний published -> superseded,
     * генерация физики и постановка задач стюарду по затронутым DQ-правилам.
     * Всё в одной транзакции (ADR-003/016/037).
     */
    @Transactional
    public int publish(String entityCode) {
        return publishDetails(entityCode).publishedVersion();
    }

    @Transactional
    public PublishReport publishDetails(String entityCode) {
        EntityRow entity = entityOrThrow(entityCode);
        VersionRow draft = repo.findDraft(entity.id())
                .orElseThrow(() -> ApiException.conflict("нет черновика для публикации"));
        List<AttributeRow> attributes = repo.attributesOf(draft.id());
        if (attributes.isEmpty()) {
            throw new ApiException("нельзя публиковать версию без атрибутов");
        }
        validateRefTargetsForPublish(attributes);

        var previousPublished = repo.findPublished(entity.id());
        List<AttributeRow> previousAttributes = previousPublished
                .map(previous -> repo.attributesOf(previous.id())).orElse(List.of());

        previousPublished.ifPresent(p -> repo.markSuperseded(p.id()));
        repo.markPublished(draft.id());

        generation.generate(entity.id(), draft.id(), entity.code(), attributes);
        int dqTasks = stewardTasks.createDqRuleReviewTasks(entity.code(),
                previousPublished.map(VersionRow::version).orElse(null),
                draft.version(), previousAttributes, attributes);
        return new PublishReport(draft.version(), dqTasks);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> describe(String entityCode) {
        EntityRow entity = entityOrThrow(entityCode);
        var published = repo.findPublished(entity.id());
        var draft = repo.findDraft(entity.id());
        Map<String, Object> description = new HashMap<>();
        description.put("entity", EntityView.from(entity));
        description.put("published", published.map(v -> Map.of(
                "version", v.version(),
                "attributes", attributeViews(repo.attributesOf(v.id())))).orElse(null));
        description.put("draft", draft.map(v -> Map.of(
                "version", v.version(),
                "attributes", attributeViews(repo.attributesOf(v.id())))).orElse(null));
        return description;
    }

    @Transactional(readOnly = true)
    public List<EntityView> list() {
        return repo.listEntities().stream().map(EntityView::from).toList();
    }

    @Transactional(readOnly = true)
    public List<ComposedTypeView> composedTypes() {
        return repo.listComposedTypes().stream().map(r -> new ComposedTypeView(r.code(), r.name(), r.fields(), r.status())).toList();
    }

    public record EnumTypeView(String code, String name, List<String> options, String status) {}

    public record ComposedTypeView(String code, String name, String fields, String status) {}

    @Transactional(readOnly = true)
    public List<MetamodelRepository.EnumTypeRow> enumTypes() {
        return repo.listEnumTypes();
    }

    @Transactional(readOnly = true)
    public List<EnumTypeView> enumTypesView() {
        return repo.listEnumTypes().stream().map(r -> new EnumTypeView(r.code(), r.name(), jsonStrings(r.options(), "enum_type.options"), r.status())).toList();
    }

    @Transactional
    public void createEnumType(String code, String name, List<String> options) {
        validateEnumType(code, name, options);
        if (repo.enumTypeExists(code)) {
            throw ApiException.conflict("enum_type уже существует: " + code);
        }
        ensureTypeCodeFree(code, "enum_type");
        try {
            repo.insertEnumType(code, name, toJson(options));
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("enum_type уже существует или код типа занят: " + code);
        }
    }

    @Transactional
    public void updateEnumType(String code, String name, List<String> options) {
        validateEnumType(code, name, options);
        repo.findEnumType(code).orElseThrow(() -> ApiException.notFound("enum_type " + code));
        repo.updateEnumType(code, name, toJson(options));
    }

    @Transactional
    public void deleteEnumType(String code) {
        repo.findEnumType(code).orElseThrow(() -> ApiException.notFound("enum_type " + code));
        int attrUsages = repo.countAttributeUsagesByEnumType(code);
        int fieldUsages = repo.countComposedTypeFieldUsagesByEnumType(code);
        if (attrUsages > 0 || fieldUsages > 0) {
            throw ApiException.conflict("нельзя удалить enum_type " + code
                    + ": используется атрибутами (" + attrUsages + ") и/или полями составных типов (" + fieldUsages + ")");
        }
        repo.deleteEnumType(code);
    }

    @Transactional
    public void archiveEnumType(String code) {
        repo.findEnumType(code).orElseThrow(() -> ApiException.notFound("enum_type " + code));
        repo.archiveEnumType(code);
    }

    @Transactional
    public void unarchiveEnumType(String code) {
        repo.findEnumType(code).orElseThrow(() -> ApiException.notFound("enum_type " + code));
        repo.unarchiveEnumType(code);
    }

    private void validateEnumType(String code, String name, List<String> options) {
        if (!ENTITY_CODE.matcher(code).matches()) {
            throw new ApiException("code enum_type должен быть ^[a-z][a-z0-9_]{0,49}$: " + code);
        }
        if (name == null || name.isBlank()) {
            throw new ApiException("название enum_type обязательно");
        }
        if (options == null || options.isEmpty() || options.stream().anyMatch(o -> o == null || o.isBlank())) {
            throw new ApiException("enum_type должен содержать непустые options");
        }
        if (new HashSet<>(options).size() != options.size()) {
            throw new ApiException("enum_type содержит дублирующиеся options");
        }
    }

    @Transactional
    public void createComposedType(String code, String name, String fieldsJson) {
        validateComposedType(code, name);
        if (repo.composedTypeExists(code)) {
            throw ApiException.conflict("composed_type уже существует: " + code);
        }
        ensureTypeCodeFree(code, "composed_type");
        String normalized = normalizeComposedTypeFields(code, fieldsJson);
        try {
            repo.insertComposedType(code, name, normalized);
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("composed_type уже существует или код типа занят: " + code);
        }
    }

    private void ensureTypeCodeFree(String code, String label) {
        if (repo.enumTypeExists(code) || repo.composedTypeExists(code) || repo.dataTypeExists(code)) {
            throw ApiException.conflict("код типа уже занят (" + label + "): " + code);
        }
    }

    @Transactional
    public void updateComposedType(String code, String name, String fieldsJson) {
        validateComposedType(code, name);
        repo.findComposedType(code).orElseThrow(() -> ApiException.notFound("composed_type " + code));
        String normalized = normalizeComposedTypeFields(code, fieldsJson);
        repo.updateComposedType(code, name, normalized);
    }

    @Transactional
    public void deleteComposedType(String code) {
        repo.findComposedType(code).orElseThrow(() -> ApiException.notFound("composed_type " + code));
        int usages = repo.countAttributeUsagesByComposedType(code);
        int fieldUsages = repo.countComposedTypeFieldUsagesByComposedType(code);
        if (usages > 0 || fieldUsages > 0) {
            throw ApiException.conflict("нельзя удалить составной тип " + code
                    + ": используется атрибутами (" + usages + ") и/или полями составных типов (" + fieldUsages + ")");
        }
        repo.deleteComposedType(code);
    }

    @Transactional
    public void archiveComposedType(String code) {
        repo.findComposedType(code).orElseThrow(() -> ApiException.notFound("composed_type " + code));
        repo.archiveComposedType(code);
    }

    @Transactional
    public void unarchiveComposedType(String code) {
        repo.findComposedType(code).orElseThrow(() -> ApiException.notFound("composed_type " + code));
        repo.unarchiveComposedType(code);
    }

    private void validateComposedType(String code, String name) {
        if (!ENTITY_CODE.matcher(code).matches()) {
            throw new ApiException("code composed_type должен быть ^[a-z][a-z0-9_]{0,49}$: " + code);
        }
        if (name == null || name.isBlank()) {
            throw new ApiException("название composed_type обязательно");
        }
    }

    private String normalizeComposedTypeFields(String typeCode, String fieldsJson) {
        final com.fasterxml.jackson.databind.JsonNode fields;
        try {
            fields = mapper.readTree(fieldsJson);
        } catch (Exception e) {
            throw new ApiException("fields должен быть корректным JSON");
        }
        if (!fields.isArray() || fields.isEmpty()) {
            throw new ApiException("fields должен быть непустым JSON-массивом");
        }
        Set<String> codes = new HashSet<>();
        List<java.util.LinkedHashMap<String, Object>> normalized = new ArrayList<>();
        for (com.fasterxml.jackson.databind.JsonNode field : fields) {
            if (field == null || !field.isObject()) {
                throw new ApiException("каждое поле composed_type должно быть объектом");
            }
            String code = text(field, "code");
            String name = text(field, "name");
            String dataType = text(field, "data_type");
            if (!ENTITY_CODE.matcher(code).matches()) {
                throw new ApiException("code поля composed_type должен быть ^[a-z][a-z0-9_]{0,49}$: " + code);
            }
            if (name.isBlank()) {
                throw new ApiException("название поля composed_type обязательно: " + code);
            }
            // Удобство: можно передать data_type = <код enum-типа> или <код составного типа>.
            String enumType = textOrNull(field, "enum_type");
            String composedType = textOrNull(field, "composed_type");
            String normalizedDataType = dataType;
            if (!DATA_TYPES.contains(normalizedDataType)) {
                if (repo.enumTypeExists(normalizedDataType)) {
                    enumType = normalizedDataType;
                    normalizedDataType = "enum";
                } else if (repo.composedTypeExists(normalizedDataType)) {
                    composedType = normalizedDataType;
                    normalizedDataType = "composed";
                } else {
                    throw new ApiException("неизвестный data_type у поля " + code + ": " + normalizedDataType
                            + " (допустимы примитивы, enum, ref, composed или код существующего перечисления/составного типа)");
                }
            }
            dataType = normalizedDataType;
            List<String> enumOptions = stringArrayOrNull(field, "enum_options");
            if ("enum".equals(dataType)) {
                boolean hasType = enumType != null && !enumType.isBlank();
                boolean hasOptions = enumOptions != null && !enumOptions.isEmpty();
                if (!hasType && !hasOptions) {
                    throw new ApiException("для enum-поля " + code
                            + " нужно указать enum_type или enum_options");
                }
                if (hasType) {
                    String enumTypeCode = enumType;
                    var et = repo.findEnumType(enumTypeCode)
                            .orElseThrow(() -> new ApiException("поле " + code
                                    + " ссылается на несуществующий enum_type: " + enumTypeCode));
                    if ("archived".equals(et.status())) {
                        throw new ApiException("поле " + code
                                + " ссылается на enum_type в архиве: " + enumTypeCode);
                    }
                }
            } else if (enumOptions != null) {
                throw new ApiException("enum_options допустимы только для enum-поля " + code);
            }
            if ("composed".equals(dataType)) {
                if (composedType == null || composedType.isBlank()) {
                    throw new ApiException("для composed-поля " + code + " нужно указать composed_type (код составного типа)");
                }
                if (composedType.equals(typeCode)) {
                    throw new ApiException("поле " + code + " не может ссылаться на тот же составной тип: " + typeCode);
                }
                String composedTypeCode = composedType;
                var st = repo.findComposedType(composedTypeCode)
                        .orElseThrow(() -> new ApiException("поле " + code + " ссылается на несуществующий composed_type: " + composedTypeCode));
                if ("archived".equals(st.status())) {
                    throw new ApiException("поле " + code + " ссылается на составной тип в архиве: " + composedTypeCode);
                }
            }
            if ("ref".equals(dataType)) {
                throw new ApiException("поле " + code + ": ref в полях составного типа пока не поддерживается");
            }
            if (!codes.add(code)) {
                throw new ApiException("дублирующийся код поля в composed_type " + typeCode + ": " + code);
            }
            java.util.LinkedHashMap<String, Object> item = new java.util.LinkedHashMap<>();
            item.put("code", code);
            item.put("name", name);
            item.put("data_type", dataType);
            com.fasterxml.jackson.databind.JsonNode requiredNode = field.get("required");
            item.put("required", requiredNode != null && requiredNode.asBoolean(false));
            com.fasterxml.jackson.databind.JsonNode multipleNode = field.get("multiple");
            boolean multiple = false;
            if (multipleNode != null && !multipleNode.isNull()) {
                if (!multipleNode.isBoolean()) {
                    throw new ApiException("поле " + code + ": multiple должен быть boolean");
                }
                multiple = multipleNode.asBoolean();
            }
            item.put("multiple", multiple);
            if ("enum".equals(dataType) && enumType != null && !enumType.isBlank()) {
                item.put("enum_type", enumType);
            }
            if (enumOptions != null) {
                item.put("enum_options", enumOptions);
            }
            if ("composed".equals(dataType)) {
                item.put("composed_type", composedType);
            }
            copyOptionalField(field, item, "validation");
            copyOptionalField(field, item, "masking_policy");
            copyOptionalField(field, item, "masking_fields");
            copyOptionalField(field, item, "personal_data");
            copyOptionalField(field, item, "deprecated");
            normalized.add(item);
        }
        return toJson(normalized);
    }

    private List<String> stringArrayOrNull(com.fasterxml.jackson.databind.JsonNode field, String name) {
        com.fasterxml.jackson.databind.JsonNode value = field.get(name);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isArray()) {
            throw new ApiException("поле " + name + " должно быть JSON-массивом строк");
        }
        List<String> result = new ArrayList<>();
        for (com.fasterxml.jackson.databind.JsonNode item : value) {
            if (item == null || !item.isTextual() || item.asText().isBlank()) {
                throw new ApiException("поле " + name + " должно содержать непустые строки");
            }
            if (result.contains(item.asText())) {
                throw new ApiException("поле " + name + " не должно содержать дубликаты");
            }
            result.add(item.asText());
        }
        return result;
    }

    private void copyOptionalField(com.fasterxml.jackson.databind.JsonNode source,
                                   java.util.LinkedHashMap<String, Object> target,
                                   String name) {
        com.fasterxml.jackson.databind.JsonNode value = source.get(name);
        if (value == null || value.isNull()) {
            return;
        }
        target.put(name, mapper.convertValue(value, Object.class));
    }

    private String textOrNull(com.fasterxml.jackson.databind.JsonNode node, String field) {
        com.fasterxml.jackson.databind.JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isTextual() || value.asText().isBlank()) {
            return null;
        }
        return value.asText();
    }

    private String text(com.fasterxml.jackson.databind.JsonNode node, String field) {
        com.fasterxml.jackson.databind.JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new ApiException("поле " + field + " обязательно");
        }
        return value.asText();
    }

    private String toJson(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (Exception e) { throw new ApiException("невалидный JSON: " + e.getMessage()); }
    }

    @Transactional(readOnly = true)
    public List<EntityVersionHistory> versions(String entityCode) {
        EntityRow entity = entityOrThrow(entityCode);
        List<VersionRow> rows = repo.listVersions(entity.id()); // DESC by version
        return rows.stream()
                .map(version -> {
                    OffsetDateTime validTo = rows.stream()
                            .filter(next -> next.version() > version.version())
                            .map(VersionRow::publishedAt)
                            .filter(ts -> ts != null)
                            .min(OffsetDateTime::compareTo)
                            .orElse(null);
                    return new EntityVersionHistory(version.version(), version.status(),
                            version.publishedAt(), validTo, attributeViews(repo.attributesOf(version.id())));
                })
                .toList();
    }

    private void validateRefTargetsForPublish(List<AttributeRow> attributes) {
        for (AttributeRow attribute : attributes) {
            if (!"ref".equals(attribute.dataType())) {
                continue;
            }
            List<String> targets;
            try {
                targets = jsonStrings(attribute.refTargets(), "ref_targets");
            } catch (ApiException e) {
                throw ApiException.unprocessable("атрибут " + attribute.code() + ": " + e.getMessage());
            }
            if (targets.isEmpty()) {
                throw ApiException.unprocessable("атрибут " + attribute.code()
                        + ": для ref нужен непустой ref_targets (список кодов сущностей)");
            }
            for (String target : targets) {
                if (repo.findEntityByCode(target).isEmpty()) {
                    throw ApiException.unprocessable("атрибут " + attribute.code()
                            + ": ref_targets ссылается на несуществующую сущность: " + target);
                }
            }
        }
    }

    private void validateSpec(AttributeSpec spec) {
        if (!ENTITY_CODE.matcher(spec.code()).matches()) {
            throw new ApiException("code атрибута должен быть ^[a-z][a-z0-9_]{0,49}$: " + spec.code());
        }
        if (!DATA_TYPES.contains(spec.dataType())) {
            throw new ApiException("неизвестный data_type: " + spec.dataType()
                    + "; допустимые: " + DATA_TYPES);
        }
        if ("enum".equals(spec.dataType())) {
            boolean hasType = spec.enumType() != null && !spec.enumType().isBlank();
            boolean hasOptions = spec.enumOptions() != null && !spec.enumOptions().isBlank();
            if (hasType) {
                var enumType = repo.findEnumType(spec.enumType())
                        .orElseThrow(() -> new ApiException("enum_type ссылается на несуществующий enum_type: " + spec.enumType()));
                if ("archived".equals(enumType.status())) {
                    throw new ApiException("enum_type в архиве, использовать нельзя: " + spec.enumType());
                }
            } else if (hasOptions) {
                List<String> options = jsonStrings(spec.enumOptions(), "enum_options");
                if (options.isEmpty() || options.stream().anyMatch(String::isBlank)) {
                    throw new ApiException("для enum нужен непустой enum_options без пустых значений");
                }
            } else {
                throw new ApiException("для enum нужен enum_type (ссылка на тип перечисления)");
            }
        }
        if ("ref".equals(spec.dataType())) {
            List<String> targets = jsonStrings(spec.refTargets(), "ref_targets");
            if (targets.isEmpty()) {
                throw new ApiException("для ref нужен непустой ref_targets (список кодов сущностей)");
            }
            if (new HashSet<>(targets).size() != targets.size()) {
                throw new ApiException("ref_targets не должен содержать дубликаты");
            }
            for (String target : targets) {
                if (repo.findEntityByCode(target).isEmpty()) {
                    throw new ApiException("ref_targets ссылается на несуществующую сущность: " + target);
                }
            }
        }
        if ("composed".equals(spec.dataType())) {
            if (spec.composedType() == null || spec.composedType().isBlank()) {
                throw new ApiException("для composed нужен composed_type (код composed_type)");
            }
            var composedType = repo.findComposedType(spec.composedType())
                    .orElseThrow(() -> new ApiException("composed_type ссылается на несуществующий composed_type: " + spec.composedType()));
            if ("archived".equals(composedType.status())) {
                throw new ApiException("составной тип в архиве, использовать нельзя: " + spec.composedType());
            }
        }
        if (spec.matchKey() && (spec.multiple() || "composed".equals(spec.dataType()))) {
            throw new ApiException("match_key не поддерживается для атрибута "
                    + (spec.multiple() ? "с multiple=true" : "типа composed") + ": " + spec.code());
        }
        if (spec.uniquePerEntity() && (spec.multiple() || "composed".equals(spec.dataType()))) {
            throw new ApiException("unique_per_entity не поддерживается для атрибута "
                    + (spec.multiple() ? "с multiple=true" : "типа composed") + ": " + spec.code());
        }
        validateValidation(spec);
        validateMasking(spec);
    }

    private void validateValidation(AttributeSpec spec) {
        String validation = spec.validation();
        if (validation == null || validation.isBlank()) {
            return;
        }
        JsonNode node;
        try {
            node = mapper.readTree(validation);
        } catch (Exception e) {
            throw new ApiException("битый JSON validation у атрибута " + spec.code());
        }
        if (node == null || !node.isObject()) {
            throw new ApiException("validation атрибута " + spec.code() + " должен быть JSON-объектом");
        }
        JsonNode regex = node.get("regex");
        if (regex == null || regex.isNull()) {
            return;
        }
        if (!regex.isTextual() || regex.asText().isBlank()) {
            throw new ApiException("validation.regex атрибута " + spec.code() + " должен быть непустой строкой");
        }
        try {
            Pattern.compile(regex.asText());
        } catch (PatternSyntaxException e) {
            throw new ApiException("некорректный validation.regex у атрибута " + spec.code()
                    + ": " + e.getDescription());
        }
    }

    private void validateMasking(AttributeSpec spec) {
        String policy = spec.maskingPolicy();
        if (!MASKING_POLICIES.contains(policy)) {
            throw new ApiException("masking_policy должен быть none, full или partial: " + policy);
        }
        if (!"partial".equals(policy)) {
            if (spec.maskingFields() != null && !spec.maskingFields().isBlank()) {
                throw new ApiException("masking_fields допускается только при masking_policy=partial: "
                        + spec.code());
            }
            return;
        }
        if (!"composed".equals(spec.dataType())) {
            throw new ApiException("частичное маскирование доступно только для composed-атрибута: "
                    + spec.code());
        }
        List<String> fields = jsonStrings(spec.maskingFields(), "masking_fields");
        if (fields.isEmpty()) {
            throw new ApiException("для частичного маскирования выберите хотя бы одно поле: " + spec.code());
        }
        if (new HashSet<>(fields).size() != fields.size()) {
            throw new ApiException("masking_fields не должен содержать дубликаты: " + spec.code());
        }
        ComposedTypeRow composedType = repo.findComposedType(spec.composedType())
                .orElseThrow(() -> new ApiException("composed_type ссылается на несуществующий composed_type: "
                        + spec.composedType()));
        Set<String> known = composedTypeFieldCodes(composedType.fields());
        for (String field : fields) {
            if (!known.contains(field)) {
                throw new ApiException("masking_fields ссылается на несуществующее поле " + field
                        + " в composed_type " + spec.composedType());
            }
        }
    }

    private Set<String> composedTypeFieldCodes(String fieldsJson) {
        try {
            com.fasterxml.jackson.databind.JsonNode fields = mapper.readTree(fieldsJson);
            Set<String> codes = new HashSet<>();
            if (fields != null && fields.isArray()) {
                for (com.fasterxml.jackson.databind.JsonNode field : fields) {
                    com.fasterxml.jackson.databind.JsonNode code = field.get("code");
                    if (code != null && code.isTextual()) {
                        codes.add(code.asText());
                    }
                }
            }
            return codes;
        } catch (Exception e) {
            throw new ApiException("не удалось прочитать поля composed_type: " + e.getMessage());
        }
    }

    private List<String> jsonStrings(String json, String field) {
        if (json == null) {
            throw new ApiException("для атрибута нужен " + field);
        }
        try {
            return mapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            throw new ApiException(field + " должен быть JSON-массивом строк");
        }
    }

    private VersionRow draftOrThrow(EntityRow entity) {
        return repo.findDraft(entity.id())
                .orElseThrow(() -> ApiException.conflict(
                        "нет черновика; создайте версию: POST /api/metamodel/entities/"
                                + entity.code() + "/draft"));
    }

    private EntityRow entityOrThrow(String code) {
        return repo.findEntityByCode(code)
                .orElseThrow(() -> ApiException.notFound("сущность " + code));
    }

    private List<AttributeView> attributeViews(List<AttributeRow> attributes) {
        return attributes.stream().map(AttributeView::from).toList();
    }

    /** Публичное представление сущности без внутреннего id. */
    public record EntityView(String code, String name, String kind, String keyPrefix, String status) {
        public static EntityView from(EntityRow row) {
            return new EntityView(row.code(), row.name(), row.kind(), row.keyPrefix(), row.status());
        }
    }

    /** Публичное представление атрибута без внутреннего id. */
    public record AttributeView(String code, String name, String dataType, boolean required,
                                boolean matchKey, boolean uniquePerEntity, boolean personalData,
                                boolean multiple, String refTargets, String enumOptions,
                                String enumType, String composedType, String validation,
                                String maskingPolicy, String maskingFields, boolean deprecated) {
        public static AttributeView from(AttributeRow row) {
            return new AttributeView(row.code(), row.name(), row.dataType(), row.required(),
                    row.matchKey(), row.uniquePerEntity(), row.personalData(), row.multiple(),
                    row.refTargets(), row.enumOptions(), row.enumType(), row.composedType(),
                    row.validation(), row.maskingPolicy(), row.maskingFields(), row.deprecated());
        }
    }

    public record EntityVersionHistory(int version, String status, OffsetDateTime publishedAt,
                                       OffsetDateTime validTo, List<AttributeView> attributes) {}

    /** Входная спецификация атрибута (jsonb-поля — сырым json-текстом). */
    public record AttributeSpec(String code, String name, String dataType,
                                boolean required, boolean matchKey, boolean uniquePerEntity,
                                boolean personalData, boolean multiple, String refTargets,
                                String enumOptions, String enumType, String composedType, String validation,
                                String maskingPolicy, String maskingFields) {

        public AttributeSpec {
            maskingPolicy = maskingPolicy == null || maskingPolicy.isBlank() ? "none" : maskingPolicy;
        }

        /** Совместимый конструктор для кода и тестов без маскирования. */
        public AttributeSpec(String code, String name, String dataType,
                             boolean required, boolean matchKey, boolean uniquePerEntity,
                             boolean personalData, boolean multiple, String refTargets,
                             String enumOptions, String enumType, String composedType, String validation) {
            this(code, name, dataType, required, matchKey, uniquePerEntity, personalData, multiple,
                    refTargets, enumOptions, enumType, composedType, validation, "none", null);
        }
    }
}
