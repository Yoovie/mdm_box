package io.mdmbox.records.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.integration.outbox.OutboxService;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;
import io.mdmbox.metamodel.store.MetamodelRepository.EntityRow;
import io.mdmbox.metamodel.store.MetamodelRepository.VersionRow;
import io.mdmbox.records.service.CreateRequestService.CreateRequest;
import io.mdmbox.records.service.CreateRequestService.CreateResponse;
import io.mdmbox.records.store.PendingRequestRepository;
import io.mdmbox.records.store.PendingRequestRepository.PendingRequestRow;
import io.mdmbox.records.store.RecordRepository;
import io.mdmbox.records.store.RecordRepository.RecordRow;

/**
 * Решения data steward по PENDING-заявкам create-request:
 * реактивировать архивную запись, заменить её match-атрибут или отклонить заявку.
 */
@Service
public class StewardService {

    private final ObjectMapper mapper;
    private final MetamodelRepository metamodel;
    private final RecordRepository records;
    private final OutboxService outbox;
    private final RecordValidator validator;
    private final ReadMaskGuard readMaskGuard;
    private final CreateRequestService createRequests;
    private final PendingRequestRepository pending;

    public StewardService(ObjectMapper mapper, MetamodelRepository metamodel,
                          RecordRepository records, OutboxService outbox,
                          RecordValidator validator, ReadMaskGuard readMaskGuard,
                          CreateRequestService createRequests, PendingRequestRepository pending) {
        this.mapper = mapper;
        this.metamodel = metamodel;
        this.records = records;
        this.outbox = outbox;
        this.validator = validator;
        this.readMaskGuard = readMaskGuard;
        this.createRequests = createRequests;
        this.pending = pending;
    }

    public List<PendingRequestRow> list(String status, int limit) {
        if (status != null && !status.isBlank()
                && !Set.of("pending", "resolved", "rejected").contains(status)) {
            throw new ApiException("неизвестный статус заявки: " + status);
        }
        return pending.list(status, limit);
    }

    @Transactional
    public PendingRequestRow reactivate(UUID id, String author, String reason) {
        requireDecision(author, reason);
        PendingRequestRow row = requirePending(id);
        requireArchivedConflict(row);
        EntityRow entity = metamodel.findEntityByCode(row.entityCode())
                .orElseThrow(() -> ApiException.notFound("сущность " + row.entityCode()));
        RecordRow record = records.findByGoldenKeyForUpdate(entity.id(), row.matchedGoldenKey())
                .orElseThrow(() -> ApiException.notFound("запись " + row.matchedGoldenKey()));
        if (!"archived".equals(record.status())) {
            throw ApiException.conflict("запись уже не в архиве: " + record.goldenKey());
        }
        RecordRepository.VersionRow current = records.findCurrentVersion(record)
                .orElseThrow(() -> ApiException.conflict("у записи нет текущей версии: " + record.goldenKey()));
        VersionRow published = metamodel.findPublished(entity.id())
                .orElseThrow(() -> ApiException.conflict("у сущности нет опубликованной версии: " + entity.code()));
        List<AttributeRow> schema = metamodel.attributesOf(published.id());
        Map<String, Object> attributes = readAttributes(current.value(), record.goldenKey());
        lockAndValidateActiveKeys(entity, record, schema, attributes);

        records.updateStatus(entity.id(), record.id(), "active");
        records.setRecordActive(entity.id(), current.id(), true);
        VersionRow entityVersion = metamodel.findVersionById(current.entityVersionId())
                .orElseThrow(() -> new IllegalStateException(
                        "не найдена версия метамодели " + current.entityVersionId()));
        outbox.append("Reactivated", entity.code(), record.goldenKey(), current.version(),
                entityVersion.version(), "steward", id.toString(),
                outbox.snapshot(record.goldenKey(), current.version(), entityVersion.version(), "active",
                        current.validFrom(), current.validTo(), attributes));

        if (!pending.resolve(id, "resolved", "reactivated", record.goldenKey(), author, reason)) {
            throw ApiException.conflict("заявка уже обработана: " + id);
        }
        createRequests.updateLoggedResult(row.requestSourceSystem(), row.requestId(), row.entityCode(),
                "OK_EXISTING", record.goldenKey(), null);
        return pending.find(id).orElseThrow();
    }

    @Transactional
    public PendingRequestRow reject(UUID id, String author, String reason) {
        requireDecision(author, reason);
        PendingRequestRow row = requirePending(id);
        if (!pending.resolve(id, "rejected", "rejected", null, author, reason)) {
            throw ApiException.conflict("заявка уже обработана: " + id);
        }
        createRequests.updateLoggedResult(row.requestSourceSystem(), row.requestId(), row.entityCode(),
                "REJECTED", null, List.of(reason));
        return pending.find(id).orElseThrow();
    }

    @Transactional
    public PendingRequestRow replaceKey(UUID id, String author, String reason, Object newValue) {
        requireDecision(author, reason);
        PendingRequestRow row = requirePending(id);
        requireArchivedConflict(row);
        EntityRow entity = metamodel.findEntityByCode(row.entityCode())
                .orElseThrow(() -> ApiException.notFound("сущность " + row.entityCode()));
        RecordRow record = records.findByGoldenKeyForUpdate(entity.id(), row.matchedGoldenKey())
                .orElseThrow(() -> ApiException.notFound("запись " + row.matchedGoldenKey()));
        if (!"archived".equals(record.status())) {
            throw ApiException.conflict("запись уже не в архиве: " + record.goldenKey());
        }
        RecordRepository.VersionRow current = records.findCurrentVersion(record)
                .orElseThrow(() -> ApiException.conflict("у записи нет текущей версии: " + record.goldenKey()));
        VersionRow published = metamodel.findPublished(entity.id())
                .orElseThrow(() -> ApiException.conflict("у сущности нет опубликованной версии: " + entity.code()));
        List<AttributeRow> schema = metamodel.attributesOf(published.id());
        AttributeRow matchedAttribute = schema.stream()
                .filter(attribute -> attribute.code().equals(row.matchedAttributeCode()))
                .findFirst()
                .orElseThrow(() -> ApiException.conflict(
                        "атрибут " + row.matchedAttributeCode() + " отсутствует в published-схеме"));
        Map<String, Object> oldAttributes = readAttributes(current.value(), record.goldenKey());
        Map<String, Object> updated = new LinkedHashMap<>(oldAttributes);
        Object oldValue = updated.get(matchedAttribute.code());
        if (newValue == null) {
            updated.remove(matchedAttribute.code());
        } else {
            updated.put(matchedAttribute.code(), newValue);
        }
        if (Objects.equals(mapper.valueToTree(oldValue), mapper.valueToTree(updated.get(matchedAttribute.code())))) {
            throw ApiException.conflict("значение атрибута " + matchedAttribute.code() + " не изменилось");
        }
        updated = RecordAttributesNormalizer.normalize(updated);
        List<String> errors = new ArrayList<>(readMaskGuard.errors(schema, updated));
        errors.addAll(validator.validate(schema, updated));
        if (!errors.isEmpty()) {
            throw ApiException.unprocessable(String.join("; ", errors));
        }

        int nextVersion = records.nextVersionNumber(entity.id(), record.id());
        records.closeVersion(entity.id(), current.id(), null);
        records.expireVersion(entity.id(), current.id());
        long versionId = records.insertVersion(entity.id(), record.id(), published.id(),
                nextVersion, toJson(updated), author, reason, null,
                "steward", id.toString(), "approved", "current", false);
        records.updateCurrentVersion(entity.id(), record.id(), versionId);
        RecordRepository.VersionRow inserted = records.findVersionById(entity.id(), versionId)
                .orElseThrow(() -> new IllegalStateException("не найдена созданная версия записи"));
        outbox.append("Updated", entity.code(), record.goldenKey(), nextVersion,
                published.version(), "steward", id.toString(),
                outbox.snapshot(record.goldenKey(), nextVersion, published.version(), "archived",
                        inserted.validFrom(), inserted.validTo(), updated));

        Map<String, Object> requestAttributes = readAttributes(row.attributes(), "pending " + id);
        CreateResponse response = createRequests.createResolved(new CreateRequest(
                row.requestSourceSystem(), row.requestId(), row.entityCode(), requestAttributes));
        if (!"OK_NEW".equals(response.result()) && !"OK_EXISTING".equals(response.result())) {
            throw ApiException.conflict("не удалось создать запись после замены ключа: "
                    + response.result());
        }
        if (!pending.resolve(id, "resolved", "key_replaced", response.golden_key(), author, reason)) {
            throw ApiException.conflict("заявка уже обработана: " + id);
        }
        createRequests.updateLoggedResult(row.requestSourceSystem(), row.requestId(), row.entityCode(),
                response.result(), response.golden_key(), response.errors());
        return pending.find(id).orElseThrow();
    }

    @Transactional
    public PendingRequestRow cancelPlannedAcceptCreate(UUID id, String author, String reason) {
        requireDecision(author, reason);
        PendingRequestRow row = requirePending(id);
        if (!"planned_key".equals(row.conflictType())) {
            throw ApiException.conflict("заявка не относится к planned-версии: " + row.conflictType());
        }
        EntityRow entity = metamodel.findEntityByCode(row.entityCode())
                .orElseThrow(() -> ApiException.notFound("сущность " + row.entityCode()));
        RecordRow record = records.findByGoldenKeyForUpdate(entity.id(), row.matchedGoldenKey())
                .orElseThrow(() -> ApiException.notFound("запись " + row.matchedGoldenKey()));
        if (!"active".equals(record.status())) {
            throw ApiException.conflict("запись уже не активна: " + record.goldenKey());
        }
        RecordRepository.VersionRow current = records.findCurrentVersion(record)
                .orElseThrow(() -> ApiException.conflict(
                        "у записи нет текущей версии: " + record.goldenKey()));
        VersionRow published = metamodel.findPublished(entity.id())
                .orElseThrow(() -> ApiException.conflict(
                        "у сущности нет опубликованной версии: " + entity.code()));
        List<AttributeRow> schema = metamodel.attributesOf(published.id());
        AttributeRow matchedAttribute = schema.stream()
                .filter(attribute -> attribute.code().equals(row.matchedAttributeCode()))
                .findFirst()
                .orElseThrow(() -> ApiException.conflict(
                        "атрибут " + row.matchedAttributeCode() + " отсутствует в published-схеме"));
        Map<String, Object> requestAttributes = RecordAttributesNormalizer.normalize(
                readAttributes(row.attributes(), "pending " + id));
        Object requestedValue = requestAttributes.get(matchedAttribute.code());
        if (requestedValue == null) {
            throw ApiException.conflict("в заявке отсутствует атрибут "
                    + matchedAttribute.code() + ": " + id);
        }

        RecordRepository.VersionRow planned = records.findPlannedVersion(
                        entity.id(), record.id(), current.version())
                .filter(version -> keyMatches(version.value(), matchedAttribute.code(),
                        requestedValue, record.goldenKey()))
                .orElse(null);
        if (planned == null) {
            if (keyMatches(current.value(), matchedAttribute.code(),
                    requestedValue, record.goldenKey())) {
                if (!pending.resolve(id, "resolved", "already_active",
                        record.goldenKey(), author, reason)) {
                    throw ApiException.conflict("заявка уже обработана: " + id);
                }
                createRequests.updateLoggedResult(row.requestSourceSystem(), row.requestId(),
                        row.entityCode(), "OK_EXISTING", record.goldenKey(), null);
                return pending.find(id).orElseThrow();
            }
        } else {
            if (!records.cancelVersion(entity.id(), planned.id())) {
                throw ApiException.conflict("planned-версия уже отменена или не является planned: "
                        + planned.version());
            }
            records.reopenVersion(entity.id(), current.id());
        }

        CreateResponse response = createRequests.createResolved(new CreateRequest(
                row.requestSourceSystem(), row.requestId(), row.entityCode(), requestAttributes));
        if (!"OK_NEW".equals(response.result()) && !"OK_EXISTING".equals(response.result())) {
            throw ApiException.conflict("не удалось принять заявку после отмены planned-версии: "
                    + response.result());
        }
        String resolution = planned != null ? "planned_cancelled" : "key_free";
        if (!pending.resolve(id, "resolved", resolution, response.golden_key(), author, reason)) {
            throw ApiException.conflict("заявка уже обработана: " + id);
        }
        createRequests.updateLoggedResult(row.requestSourceSystem(), row.requestId(), row.entityCode(),
                response.result(), response.golden_key(), response.errors());
        return pending.find(id).orElseThrow();
    }

    private void requireArchivedConflict(PendingRequestRow row) {
        if (!"archived_key".equals(row.conflictType())) {
            throw ApiException.conflict("заявка относится к planned-версии записи "
                    + row.matchedGoldenKey() + "; используйте cancel-planned-accept-create");
        }
    }

    private boolean keyMatches(String value, String attributeCode, Object expected,
                               String goldenKey) {
        try {
            JsonNode attributes = mapper.readTree(value);
            JsonNode actual = attributes == null ? null : attributes.get(attributeCode);
            return actual != null && actual.equals(mapper.valueToTree(expected));
        } catch (Exception e) {
            throw new ApiException("битый jsonb у записи " + goldenKey);
        }
    }

    private PendingRequestRow requirePending(UUID id) {
        PendingRequestRow row = pending.find(id)
                .orElseThrow(() -> ApiException.notFound("заявка " + id));
        if (!"pending".equals(row.status())) {
            throw ApiException.conflict("заявка уже обработана: " + id);
        }
        return row;
    }

    private void requireDecision(String author, String reason) {
        if (author == null || author.isBlank() || reason == null || reason.isBlank()) {
            throw new ApiException("author и reason обязательны");
        }
    }

    private void lockAndValidateActiveKeys(EntityRow entity, RecordRow record,
                                           List<AttributeRow> schema, Map<String, Object> attributes) {
        List<AttributeRow> keyAttributes = schema.stream()
                .filter(attribute -> attribute.matchKey() || attribute.uniquePerEntity())
                .filter(attribute -> !attribute.multiple() && !"composed".equals(attribute.dataType()))
                .sorted(Comparator.comparing(AttributeRow::code))
                .toList();
        Map<AttributeRow, Object> values = new LinkedHashMap<>();
        for (AttributeRow attribute : keyAttributes) {
            Object value = attributes.get(attribute.code());
            if (value != null) {
                values.put(attribute, value);
                records.lockKey(entity.id(), attribute.code(), value.toString());
            }
        }
        for (var entry : values.entrySet()) {
            AttributeRow attribute = entry.getKey();
            var holders = records.findLiveKeyHolders(entity.id(), attribute.code(), entry.getValue().toString());
            var conflict = holders.stream()
                    .filter(holder -> !holder.goldenKey().equals(record.goldenKey()))
                    .findFirst().orElse(null);
            if (conflict != null) {
                throw ApiException.conflict("нельзя реактивировать " + record.goldenKey()
                        + ": значение атрибута " + attributeLabel(attribute)
                        + " уже используется активной записью " + conflict.goldenKey());
            }
        }
    }

    private String attributeLabel(AttributeRow attr) {
        return attr.name() == null || attr.name().isBlank()
                ? attr.code()
                : "«" + attr.name() + "» (" + attr.code() + ")";
    }

    private Map<String, Object> readAttributes(String value, String goldenKey) {
        try {
            Map<String, Object> result = mapper.readValue(value,
                    new TypeReference<LinkedHashMap<String, Object>>() {});
            return result == null ? new LinkedHashMap<>() : result;
        } catch (Exception e) {
            throw new ApiException("битый jsonb у " + goldenKey);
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
