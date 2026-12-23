package io.mdmbox.records.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.integration.outbox.OutboxService;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;
import io.mdmbox.metamodel.store.MetamodelRepository.EntityRow;
import io.mdmbox.metamodel.store.MetamodelRepository.VersionRow;
import io.mdmbox.records.store.RecordRepository;

/**
 * Create-request (ADR-005): единственная точка создания записей.
 *
 * Поток: идемпотентность (create_request_log) -> загрузка published-версии
 * метамодели -> валидация -> точный матчинг по match_key -> OK_EXISTING |
 * PENDING для match-ключа архивной записи -> создание записи + версия 1 +
 * outbox Created -> лог результата. Всё — в одной транзакции.
 */
@Service
public class CreateRequestService {

    public record CreateRequest(String request_source_system, String request_id,
                                String entity_code, Map<String, Object> attributes) {}

    public record CreateResponse(String result, String golden_key, List<String> errors) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final MetamodelRepository metamodel;
    private final RecordRepository records;
    private final OutboxService outbox;
    private final RecordValidator validator;
    private final ReadMaskGuard readMaskGuard;

    public CreateRequestService(JdbcTemplate jdbc, ObjectMapper mapper,
                                MetamodelRepository metamodel, RecordRepository records,
                                OutboxService outbox, RecordValidator validator,
                                ReadMaskGuard readMaskGuard) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.metamodel = metamodel;
        this.records = records;
        this.outbox = outbox;
        this.validator = validator;
        this.readMaskGuard = readMaskGuard;
    }

    @Transactional
    public CreateResponse handle(CreateRequest request) {
        validateIdentity(request);
        lock(lockKey("create-request", request.entity_code(),
                request.request_source_system(), request.request_id()));

        // 1. Идемпотентность: повтор того же запроса возвращает сохранённый результат
        var existing = findLoggedResult(request);
        if (existing != null) {
            return existing;
        }
        return process(request, true);
    }

    /**
     * Создание записи после решения стюарда по PENDING-заявке.
     * Лог исходного create-request обновляет вызывающий сервис (StewardService).
     */
    @Transactional
    public CreateResponse createResolved(CreateRequest request) {
        validateIdentity(request);
        return process(request, false);
    }

    private CreateResponse process(CreateRequest request, boolean logResults) {
        EntityRow entity = metamodel.findEntityByCode(request.entity_code())
                .orElseThrow(() -> ApiException.notFound("сущность " + request.entity_code()));
        VersionRow published = metamodel.findPublished(entity.id())
                .orElseThrow(() -> ApiException.conflict(
                        "у сущности нет опубликованной версии: " + entity.code()));
        List<AttributeRow> schema = metamodel.attributesOf(published.id());
        Map<String, Object> attributes = RecordAttributesNormalizer.normalize(request.attributes());

        // 2. Валидация по схеме published-версии, включая запрет записи маркера маски
        List<String> errors = new ArrayList<>(readMaskGuard.errors(schema, attributes));
        errors.addAll(validator.validate(schema, attributes));
        if (!errors.isEmpty()) {
            if (!logResults) {
                throw ApiException.unprocessable(String.join("; ", errors));
            }
            logResult(request, "REJECTED", null, errors);
            return new CreateResponse("REJECTED", null, errors);
        }

        // 3. Общие advisory locks сериализуют запросы с пересекающимися match/unique-ключами.
        List<AttributeRow> keyAttributes = schema.stream()
                .filter(attr -> attr.matchKey() || attr.uniquePerEntity())
                .sorted(Comparator.comparing(AttributeRow::code))
                .toList();
        for (AttributeRow attr : keyAttributes) {
            if (!isKeyCandidate(attr)) {
                continue;
            }
            Object candidate = attributes.get(attr.code());
            if (candidate != null) {
                records.lockKey(entity.id(), attr.code(), candidate.toString());
            }
        }
        List<AttributeRow> matchAttributes = schema.stream()
                .filter(AttributeRow::matchKey)
                .sorted(Comparator.comparing(AttributeRow::code))
                .toList();
        for (AttributeRow attr : matchAttributes) {
            if (!isKeyCandidate(attr)) {
                continue;
            }
            Object candidate = attributes.get(attr.code());
            if (candidate == null) {
                continue;
            }
            var holders = records.findLiveKeyHolders(entity.id(), attr.code(), candidate.toString());
            var currentHolder = holders.stream().filter(RecordRepository.KeyHolder::current)
                    .findFirst().orElse(null);
            if (currentHolder != null) {
                if (logResults) {
                    logResult(request, "OK_EXISTING", currentHolder.goldenKey(), null);
                }
                return new CreateResponse("OK_EXISTING", currentHolder.goldenKey(), null);
            }
        }
        for (AttributeRow attr : keyAttributes) {
            if (!isKeyCandidate(attr)) {
                continue;
            }
            Object candidate = attributes.get(attr.code());
            if (candidate == null) {
                continue;
            }
            var holders = records.findLiveKeyHolders(entity.id(), attr.code(), candidate.toString());
            if (!holders.isEmpty()) {
                RecordRepository.KeyHolder holder = holders.get(0);
                if (holder.current()) {
                    throw ApiException.conflict("значение атрибута " + attributeLabel(attr)
                            + " уже используется записью " + holder.goldenKey()
                            + holderStatus(holder) + "; извините");
                }
                String message = "значение атрибута " + attributeLabel(attr)
                        + " зарезервировано planned-версией записи " + holder.goldenKey()
                        + "; запрос передан data steward";
                if (!logResults) {
                    throw ApiException.conflict(message);
                }
                enqueuePending(request, attributes, attr.code(), holder.goldenKey(), "planned_key");
                List<String> pendingErrors = List.of(message);
                logResult(request, "PENDING", null, pendingErrors);
                return new CreateResponse("PENDING", null, pendingErrors);
            }
        }
        for (AttributeRow attr : matchAttributes) {
            if (!isKeyCandidate(attr)) {
                continue;
            }
            Object candidate = attributes.get(attr.code());
            if (candidate == null) {
                continue;
            }
            var archived = records.findArchivedKeyHolders(entity.id(), attr.code(), candidate.toString());
            if (!archived.isEmpty()) {
                RecordRepository.KeyHolder holder = archived.get(0);
                String message = "match-ключ атрибута " + attributeLabel(attr)
                        + " принадлежит архивной записи " + holder.goldenKey()
                        + "; запрос передан data steward";
                if (!logResults) {
                    throw ApiException.conflict(message);
                }
                enqueuePending(request, attributes, attr.code(), holder.goldenKey(), "archived_key");
                List<String> pendingErrors = List.of(message);
                logResult(request, "PENDING", null, pendingErrors);
                return new CreateResponse("PENDING", null, pendingErrors);
            }
        }

        // 4. Создание: golden key из последовательности, запись, версия 1,
        //    указатель current_version_id, outbox Created (ADR-007).
        long seq = records.nextGoldenSeq(entity.id());
        String goldenKey = "%s-%06d".formatted(entity.keyPrefix(), seq);
        long recordId = records.insertRecord(entity.id(), goldenKey);

        String valueJson = toJson(attributes);
        long versionId = records.insertVersion(entity.id(), recordId, published.id(),
                1, valueJson, request.request_source_system(), "create-request", null,
                request.request_source_system(), request.request_id(), "approved", "current", true);
        records.updateCurrentVersion(entity.id(), recordId, versionId);
        RecordRepository.VersionRow inserted = records.findVersionById(entity.id(), versionId)
                .orElseThrow(() -> new IllegalStateException("не найдена созданная версия записи"));

        outbox.append("Created", entity.code(), goldenKey, 1, published.version(),
                request.request_source_system(), request.request_id(),
                outbox.snapshot(goldenKey, 1, published.version(), "active",
                        inserted.validFrom(), inserted.validTo(), attributes));

        if (logResults) {
            logResult(request, "OK_NEW", goldenKey, null);
        }
        return new CreateResponse("OK_NEW", goldenKey, null);
    }

    // ------------------------------------------------------------------

    private boolean isKeyCandidate(AttributeRow attr) {
        return !attr.multiple() && !"composed".equals(attr.dataType());
    }

    private String attributeLabel(AttributeRow attr) {
        return attr.name() == null || attr.name().isBlank()
                ? attr.code()
                : "«" + attr.name() + "» (" + attr.code() + ")";
    }

    private String holderStatus(RecordRepository.KeyHolder holder) {
        return "archived".equals(holder.recordStatus()) ? " (запись в архиве)" : "";
    }

    private void enqueuePending(CreateRequest request, Map<String, Object> attributes,
                                String attributeCode, String goldenKey, String conflictType) {
        try {
            jdbc.update(
                    """
                    INSERT INTO create_pending_request (request_source_system, request_id,
                                                        entity_code, attributes,
                                                        matched_golden_key, matched_attribute_code,
                                                        conflict_type)
                    VALUES (?, ?, ?, ?::jsonb, ?, ?, ?)
                    ON CONFLICT (request_source_system, request_id, entity_code) DO NOTHING
                    """,
                    request.request_source_system(), request.request_id(), request.entity_code(),
                    toJson(attributes), goldenKey, attributeCode, conflictType);
        } catch (Exception e) {
            throw new ApiException("не удалось поставить запрос в очередь data steward: "
                    + e.getMessage());
        }
    }

    private void validateIdentity(CreateRequest request) {
        if (request == null || request.request_source_system() == null
                || request.request_source_system().isBlank()
                || request.request_id() == null || request.request_id().isBlank()
                || request.entity_code() == null || request.entity_code().isBlank()) {
            throw new ApiException(
                    "request_source_system, request_id и entity_code обязательны");
        }
    }

    private String lockKey(String namespace, String... parts) {
        StringBuilder key = new StringBuilder(namespace);
        for (String part : parts) {
            key.append('|').append(part.length()).append(':').append(part);
        }
        return key.toString();
    }

    private void lock(String key) {
        jdbc.queryForObject(
                "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", Object.class, key);
    }

    private CreateResponse findLoggedResult(CreateRequest request) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                """
                SELECT result, golden_key, errors
                FROM create_request_log
                WHERE request_source_system = ? AND request_id = ? AND entity_code = ?
                """,
                request.request_source_system(), request.request_id(), request.entity_code());
        if (rows.isEmpty()) {
            return null;
        }
        Map<String, Object> row = rows.get(0);
        List<String> errors = null;
        if (row.get("errors") != null) {
            try {
                errors = mapper.readValue(row.get("errors").toString(),
                        mapper.getTypeFactory().constructCollectionType(List.class, String.class));
            } catch (Exception e) {
                throw new ApiException("битый лог create_request: " + e.getMessage());
            }
        }
        return new CreateResponse((String) row.get("result"), (String) row.get("golden_key"), errors);
    }

    private void logResult(CreateRequest request, String result, String goldenKey, List<String> errors) {
        try {
            jdbc.update("""
                    INSERT INTO create_request_log (request_source_system, request_id,
                                                    entity_code, result, golden_key, errors)
                    VALUES (?, ?, ?, ?, ?, ?::jsonb)
                    """,
                    request.request_source_system(), request.request_id(), request.entity_code(),
                    result, goldenKey, errors == null ? null : mapper.writeValueAsString(errors));
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("не удалось записать create_request_log: " + e.getMessage());
        }
    }

    public void updateLoggedResult(String requestSourceSystem, String requestId,
                                   String entityCode, String result, String goldenKey,
                                   List<String> errors) {
        try {
            jdbc.update(
                    """
                    UPDATE create_request_log
                    SET result = ?, golden_key = ?, errors = ?::jsonb
                    WHERE request_source_system = ? AND request_id = ? AND entity_code = ?
                    """,
                    result, goldenKey, errors == null ? null : mapper.writeValueAsString(errors),
                    requestSourceSystem, requestId, entityCode);
        } catch (Exception e) {
            throw new ApiException("не удалось обновить create_request_log: " + e.getMessage());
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
