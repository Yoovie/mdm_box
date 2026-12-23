package io.mdmbox.records.service;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.integration.outbox.OutboxService;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;
import io.mdmbox.metamodel.store.MetamodelRepository.EntityRow;
import io.mdmbox.metamodel.store.MetamodelRepository.VersionRow;
import io.mdmbox.records.store.RecordRepository;
import io.mdmbox.records.store.RecordRepository.RecordRow;

@Service
public class UpdateRecordService {

    public record UpdateRequest(int expected_version, String request_source_system,
                                String request_id, String author, String change_reason,
                                String valid_from, Map<String, Object> attributes) {}

    public record UpdateResponse(String golden_key, int record_version, int entity_version) {}

    private final ObjectMapper mapper;
    private final MetamodelRepository metamodel;
    private final RecordRepository records;
    private final OutboxService outbox;
    private final RecordValidator validator;
    private final ReadMaskGuard readMaskGuard;

    public UpdateRecordService(ObjectMapper mapper, MetamodelRepository metamodel,
                               RecordRepository records, OutboxService outbox,
                               RecordValidator validator, ReadMaskGuard readMaskGuard) {
        this.mapper = mapper;
        this.metamodel = metamodel;
        this.records = records;
        this.outbox = outbox;
        this.validator = validator;
        this.readMaskGuard = readMaskGuard;
    }

    @Transactional
    public UpdateResponse handle(String entityCode, String goldenKey, UpdateRequest request) {
        return apply(entityCode, goldenKey, request, false);
    }

    @Transactional
    public UpdateResponse handlePatch(String entityCode, String goldenKey, UpdateRequest request) {
        return apply(entityCode, goldenKey, request, true);
    }

    /**
     * Та же логика без собственной транзакции: вызывающий код (например,
     * массовое обновление через CSV) держит транзакцию строки и сам решает,
     * как обработать бизнес-ошибку, не помечая её rollback-only.
     */
    UpdateResponse apply(String entityCode, String goldenKey, UpdateRequest request) {
        return apply(entityCode, goldenKey, request, false);
    }

    private UpdateResponse apply(String entityCode, String goldenKey, UpdateRequest request,
                                 boolean partial) {
        if (request == null) {
            throw new ApiException("запрос обновления не передан");
        }
        String correlationId = request.request_id() == null || request.request_id().isBlank()
                ? UUID.randomUUID().toString() : request.request_id().trim();
        EntityRow entity = metamodel.findEntityByCode(entityCode)
                .orElseThrow(() -> ApiException.notFound("сущность " + entityCode));
        RecordRow record = records.findByGoldenKeyForUpdate(entity.id(), goldenKey)
                .orElseThrow(() -> ApiException.notFound("запись " + goldenKey));
        if (!"active".equals(record.status())) {
            throw ApiException.conflict("нельзя обновить запись со статусом " + record.status());
        }

        RecordRepository.VersionRow current = records.findCurrentVersion(record)
                .orElseThrow(() -> ApiException.conflict("у записи нет текущей версии: " + goldenKey));
        if (current.version() != request.expected_version()) {
            throw ApiException.conflict("ожидалась версия %d, текущая — %d"
                    .formatted(request.expected_version(), current.version()));
        }

        VersionRow published = metamodel.findPublished(entity.id())
                .orElseThrow(() -> ApiException.conflict(
                        "у сущности нет опубликованной версии: " + entity.code()));
        List<AttributeRow> schema = metamodel.attributesOf(published.id());
        Map<String, Object> attributes = partial
                ? patchAttributes(current, goldenKey, request.attributes())
                : RecordAttributesNormalizer.normalize(request.attributes());
        if (attributes == null) {
            throw ApiException.unprocessable("attributes не переданы");
        }
        List<String> errors = new ArrayList<>(readMaskGuard.errors(schema, attributes));
        errors.addAll(validator.validate(schema, attributes));
        if (!errors.isEmpty()) {
            throw ApiException.unprocessable(String.join("; ", errors));
        }
        lockKeyAttributes(entity, schema, attributes);
        validateUniqueKeys(entity, current, goldenKey, schema, attributes);

        if (records.hasPendingVersion(entity.id(), record.id(), current.version())) {
            throw ApiException.conflict(
                    "есть запланированная версия; сначала дождитесь активации или отмените её");
        }

        int nextVersion = records.nextVersionNumber(entity.id(), record.id());
        String validFrom = request.valid_from();
        Instant parsedValidFrom = validFrom == null ? null : parseValidFrom(validFrom);
        Instant now = Instant.now();
        boolean future = parsedValidFrom != null && parsedValidFrom.isAfter(now);
        boolean backdated = parsedValidFrom != null && parsedValidFrom.isBefore(now);
        if (backdated && (request.change_reason() == null || request.change_reason().isBlank())) {
            throw new ApiException("change_reason обязателен при valid_from в прошлом");
        }
        if (validFrom != null && records.validFromBeforeVersion(
                entity.id(), current.id(), validFrom)) {
            throw new ApiException("valid_from раньше начала текущей версии");
        }

        records.closeVersion(entity.id(), current.id(), validFrom);
        if (!future) {
            // Новая current-версия вставляется до переключения указателя, поэтому
            // старая должна выйти из partial unique-индекса заранее.
            records.expireVersion(entity.id(), current.id());
        }
        long versionId = records.insertVersion(entity.id(), record.id(), published.id(),
                nextVersion, toJson(attributes), request.author(), request.change_reason(),
                validFrom, request.request_source_system(), correlationId, "approved",
                future ? "planned" : "current", true);
        if (!future) {
            records.updateCurrentVersion(entity.id(), record.id(), versionId);
            RecordRepository.VersionRow inserted = records.findVersionById(entity.id(), versionId)
                    .orElseThrow(() -> new IllegalStateException("не найдена созданная версия записи"));
            outbox.append("Updated", entity.code(), goldenKey, nextVersion, published.version(),
                    request.request_source_system(), correlationId,
                    outbox.snapshot(goldenKey, nextVersion, published.version(), record.status(),
                            inserted.validFrom(), inserted.validTo(), attributes));
        }
        return new UpdateResponse(goldenKey, nextVersion, published.version());
    }

    @Transactional
    public void cancelScheduledVersion(String entityCode, String goldenKey, int version) {
        EntityRow entity = metamodel.findEntityByCode(entityCode)
                .orElseThrow(() -> ApiException.notFound("сущность " + entityCode));
        RecordRow record = records.findByGoldenKeyForUpdate(entity.id(), goldenKey)
                .orElseThrow(() -> ApiException.notFound("запись " + goldenKey));
        RecordRepository.VersionRow current = records.findCurrentVersion(record)
                .orElseThrow(() -> ApiException.conflict("у записи нет текущей версии: " + goldenKey));
        if (version <= current.version()) {
            throw ApiException.conflict("можно отменить только версию новее текущей");
        }
        RecordRepository.VersionRow scheduled = records.findVersion(entity.id(), record.id(), version)
                .orElseThrow(() -> ApiException.notFound(
                        "версия %d записи %s".formatted(version, goldenKey)));
        if ("cancelled".equals(scheduled.status())) {
            throw ApiException.conflict("версия %d уже отменена".formatted(version));
        }
        if (!"approved".equals(scheduled.workflowStatus())) {
            throw ApiException.conflict(
                    "можно отменить только утверждённую запланированную версию; статус: "
                            + scheduled.workflowStatus());
        }
        if (!"planned".equals(scheduled.status())) {
            throw ApiException.conflict(
                    "можно отменить только запланированную версию; статус: " + scheduled.status());
        }

        if (!records.cancelVersion(entity.id(), scheduled.id())) {
            throw ApiException.conflict("версия %d уже отменена или является текущей".formatted(version));
        }
        records.reopenVersion(entity.id(), current.id());
    }

    private Map<String, Object> patchAttributes(RecordRepository.VersionRow current,
                                                String goldenKey, Map<String, Object> patch) {
        if (patch == null) {
            throw ApiException.unprocessable("attributes не переданы");
        }
        Map<String, Object> base;
        try {
            base = mapper.readValue(current.value(), new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (Exception e) {
            throw new ApiException("битый jsonb у записи " + goldenKey);
        }
        return RecordAttributesNormalizer.normalize(mergePatch(base, patch));
    }

    private Map<String, Object> mergePatch(Map<String, Object> base, Map<String, Object> patch) {
        Map<String, Object> result = new LinkedHashMap<>(base);
        for (Map.Entry<String, Object> entry : patch.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (value == null) {
                result.remove(key);
                continue;
            }
            Object current = result.get(key);
            if (value instanceof Map<?, ?> patchMap && current instanceof Map<?, ?> baseMap) {
                result.put(key, mergePatch(asStringMap(baseMap), asStringMap(patchMap)));
            } else {
                result.put(key, value);
            }
        }
        return result;
    }

    private Map<String, Object> asStringMap(Map<?, ?> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            result.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return result;
    }

    private void lockKeyAttributes(EntityRow entity, List<AttributeRow> schema,
                                   Map<String, Object> attributes) {
        schema.stream()
                .filter(attribute -> attribute.matchKey() || attribute.uniquePerEntity())
                .filter(attribute -> !attribute.multiple()
                        && !"composed".equals(attribute.dataType()))
                .sorted(java.util.Comparator.comparing(AttributeRow::code))
                .forEach(attribute -> {
                    Object value = attributes.get(attribute.code());
                    if (value != null) {
                        records.lockKey(entity.id(), attribute.code(), value.toString());
                    }
                });
    }

    private void validateUniqueKeys(EntityRow entity, RecordRepository.VersionRow current,
                                    String goldenKey, List<AttributeRow> schema,
                                    Map<String, Object> attributes) {
        for (AttributeRow attribute : schema.stream()
                .filter(item -> item.matchKey() || item.uniquePerEntity())
                .filter(item -> !item.multiple() && !"composed".equals(item.dataType()))
                .sorted(java.util.Comparator.comparing(AttributeRow::code))
                .toList()) {
            Object value = attributes.get(attribute.code());
            if (value == null) {
                continue;
            }
            var holders = records.findLiveKeyHolders(entity.id(), attribute.code(), value.toString());
            var conflict = holders.stream()
                    .filter(holder -> !holder.goldenKey().equals(goldenKey))
                    .findFirst().orElse(null);
            if (conflict != null) {
                throw ApiException.conflict(conflict.current()
                        ? "значение атрибута " + attributeLabel(attribute) + " уже используется записью "
                                + conflict.goldenKey()
                                + ("archived".equals(conflict.recordStatus()) ? " (запись в архиве)" : "")
                                + "; извините"
                        : "значение атрибута " + attributeLabel(attribute)
                                + " уже зарезервировано записью " + conflict.goldenKey()
                                + " (будущая версия); извините");
            }
            var archived = records.findArchivedKeyHolders(entity.id(), attribute.code(), value.toString());
            if (!archived.isEmpty()) {
                Object previous = currentAttributeValue(current, attribute.code(), goldenKey);
                if (!Objects.equals(mapper.valueToTree(previous), mapper.valueToTree(value))) {
                    throw ApiException.conflict("значение атрибута " + attributeLabel(attribute)
                            + " принадлежит архивной записи " + archived.get(0).goldenKey()
                            + "; требуется решение data steward");
                }
            }
        }
    }

    private Object currentAttributeValue(RecordRepository.VersionRow current, String attributeCode,
                                         String goldenKey) {
        try {
            Map<String, Object> currentAttributes = mapper.readValue(current.value(),
                    new TypeReference<LinkedHashMap<String, Object>>() {});
            return currentAttributes.get(attributeCode);
        } catch (Exception e) {
            throw new ApiException("битый jsonb у записи " + goldenKey);
        }
    }

    private String attributeLabel(AttributeRow attr) {
        return attr.name() == null || attr.name().isBlank()
                ? attr.code()
                : "«" + attr.name() + "» (" + attr.code() + ")";
    }

    private Instant parseValidFrom(String validFrom) {
        try {
            return OffsetDateTime.parse(validFrom).toInstant();
        } catch (DateTimeParseException e) {
            throw new ApiException("valid_from должен быть ISO-8601: " + validFrom);
        }
    }

    private String toJson(Map<String, Object> attributes) {
        try {
            return mapper.writeValueAsString(attributes);
        } catch (Exception e) {
            throw new ApiException("не удалось сериализовать attributes: " + e.getMessage());
        }
    }
}
