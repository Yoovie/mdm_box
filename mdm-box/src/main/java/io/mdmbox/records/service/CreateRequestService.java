package io.mdmbox.records.service;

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
 * создание записи + версия 1 + outbox Created -> лог результата.
 * Всё — в одной транзакции.
 */
@Service
public class CreateRequestService {

    public record CreateRequest(String source_system, String source_request_id,
                                String entity_code, Map<String, Object> attributes) {}

    public record CreateResponse(String result, String golden_key, List<String> errors) {}

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final MetamodelRepository metamodel;
    private final RecordRepository records;
    private final OutboxService outbox;
    private final RecordValidator validator;

    public CreateRequestService(JdbcTemplate jdbc, ObjectMapper mapper,
                                MetamodelRepository metamodel, RecordRepository records,
                                OutboxService outbox, RecordValidator validator) {
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.metamodel = metamodel;
        this.records = records;
        this.outbox = outbox;
        this.validator = validator;
    }

    @Transactional
    public CreateResponse handle(CreateRequest request) {
        validateIdentity(request);
        lock(lockKey("create-request", request.entity_code(),
                request.source_system(), request.source_request_id()));

        // 1. Идемпотентность: повтор того же запроса возвращает сохранённый результат
        var existing = findLoggedResult(request);
        if (existing != null) {
            return existing;
        }

        EntityRow entity = metamodel.findEntityByCode(request.entity_code())
                .orElseThrow(() -> ApiException.notFound("сущность " + request.entity_code()));
        VersionRow published = metamodel.findPublished(entity.id())
                .orElseThrow(() -> ApiException.conflict(
                        "у сущности нет опубликованной версии: " + entity.code()));
        List<AttributeRow> schema = metamodel.attributesOf(published.id());

        // 2. Валидация по схеме published-версии
        List<String> errors = validator.validate(schema, request.attributes());
        if (!errors.isEmpty()) {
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
            Object candidate = request.attributes().get(attr.code());
            if (candidate != null) {
                records.lockKey(entity.id(), attr.code(), candidate.toString());
            }
        }
        for (AttributeRow attr : schema.stream()
                .filter(AttributeRow::matchKey)
                .sorted(Comparator.comparing(AttributeRow::code))
                .toList()) {
            if (!isKeyCandidate(attr)) {
                continue;
            }
            Object candidate = request.attributes().get(attr.code());
            if (candidate == null) {
                continue;
            }
            var holders = records.findLiveKeyHolders(entity.id(), attr.code(), candidate.toString());
            var currentHolder = holders.stream().filter(RecordRepository.KeyHolder::current)
                    .findFirst().orElse(null);
            if (currentHolder != null) {
                logResult(request, "OK_EXISTING", currentHolder.goldenKey(), null);
                return new CreateResponse("OK_EXISTING", currentHolder.goldenKey(), null);
            }
        }
        for (AttributeRow attr : keyAttributes) {
            if (!isKeyCandidate(attr)) {
                continue;
            }
            Object candidate = request.attributes().get(attr.code());
            if (candidate == null) {
                continue;
            }
            var holders = records.findLiveKeyHolders(entity.id(), attr.code(), candidate.toString());
            if (!holders.isEmpty()) {
                RecordRepository.KeyHolder holder = holders.get(0);
                throw ApiException.conflict(holder.current()
                        ? "значение атрибута " + attributeLabel(attr) + " уже используется записью "
                                + holder.goldenKey() + "; извините"
                        : "значение атрибута " + attributeLabel(attr)
                                + " уже зарезервировано записью " + holder.goldenKey()
                                + " (будущая версия); извините");
            }
        }

        // 4. Создание: golden key из последовательности, запись, версия 1,
        //    указатель current_version_id, outbox Created (ADR-007).
        long seq = records.nextGoldenSeq(entity.id());
        String goldenKey = "%s-%06d".formatted(entity.keyPrefix(), seq);
        long recordId = records.insertRecord(entity.id(), goldenKey);

        String valueJson = toJson(request.attributes());
        long versionId = records.insertVersion(entity.id(), recordId, published.id(),
                1, valueJson, request.source_system(), "create-request", null,
                request.source_system(), request.source_request_id(), "approved", "current");
        records.updateCurrentVersion(entity.id(), recordId, versionId);
        RecordRepository.VersionRow inserted = records.findVersionById(entity.id(), versionId)
                .orElseThrow(() -> new IllegalStateException("не найдена созданная версия записи"));

        outbox.append("Created", entity.code(), goldenKey, published.version(),
                request.source_system(), request.source_request_id(),
                outbox.snapshot(goldenKey, 1, published.version(), "active",
                        inserted.validFrom(), inserted.validTo(), request.attributes()));

        logResult(request, "OK_NEW", goldenKey, null);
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

    private void validateIdentity(CreateRequest request) {
        if (request == null || request.source_system() == null || request.source_system().isBlank()
                || request.source_request_id() == null || request.source_request_id().isBlank()
                || request.entity_code() == null || request.entity_code().isBlank()) {
            throw new ApiException(
                    "source_system, source_request_id и entity_code обязательны");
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
                WHERE source_system = ? AND source_request_id = ? AND entity_code = ?
                """,
                request.source_system(), request.source_request_id(), request.entity_code());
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
                    INSERT INTO create_request_log (source_system, source_request_id,
                                                    entity_code, result, golden_key, errors)
                    VALUES (?, ?, ?, ?, ?, ?::jsonb)
                    """,
                    request.source_system(), request.source_request_id(), request.entity_code(),
                    result, goldenKey, errors == null ? null : mapper.writeValueAsString(errors));
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("не удалось записать create_request_log: " + e.getMessage());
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
