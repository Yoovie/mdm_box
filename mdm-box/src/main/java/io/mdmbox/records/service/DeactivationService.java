package io.mdmbox.records.service;

import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.integration.outbox.OutboxService;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.EntityRow;
import io.mdmbox.metamodel.store.MetamodelRepository.VersionRow;
import io.mdmbox.records.store.RecordRepository;
import io.mdmbox.records.store.RecordRepository.RecordRow;

/**
 * Деактивация записи (ADR-006): статус active -> archived без изменения
 * версий и valid-time. Событие Deactivated пишется в outbox в той же
 * транзакции и несёт полный снапшот текущей версии (ADR-007).
 */
@Service
public class DeactivationService {

    public record DeactivateRequest(String request_source_system, String request_id,
                                    String author, String change_reason) {}

    public record DeactivateResponse(String golden_key, String status, int record_version) {}

    private final ObjectMapper mapper;
    private final MetamodelRepository metamodel;
    private final RecordRepository records;
    private final OutboxService outbox;

    public DeactivationService(ObjectMapper mapper, MetamodelRepository metamodel,
                               RecordRepository records, OutboxService outbox) {
        this.mapper = mapper;
        this.metamodel = metamodel;
        this.records = records;
        this.outbox = outbox;
    }

    @Transactional
    public DeactivateResponse handle(String entityCode, String goldenKey, DeactivateRequest request) {
        return apply(entityCode, goldenKey, request);
    }

    /**
     * Та же логика без собственной транзакции: массовая архивация через CSV
     * держит транзакцию строки и сама обрабатывает бизнес-отказы.
     */
    DeactivateResponse apply(String entityCode, String goldenKey, DeactivateRequest request) {
        if (request == null || request.author() == null || request.author().isBlank()
                || request.change_reason() == null || request.change_reason().isBlank()) {
            throw new ApiException("author и change_reason обязательны");
        }
        String correlationId = request.request_id() == null || request.request_id().isBlank()
                ? UUID.randomUUID().toString() : request.request_id().trim();
        EntityRow entity = metamodel.findEntityByCode(entityCode)
                .orElseThrow(() -> ApiException.notFound("сущность " + entityCode));
        RecordRow record = records.findByGoldenKeyForUpdate(entity.id(), goldenKey)
                .orElseThrow(() -> ApiException.notFound("запись " + goldenKey));
        if (!"active".equals(record.status())) {
            throw ApiException.conflict("запись уже " + record.status() + ": " + goldenKey);
        }
        RecordRepository.VersionRow current = records.findCurrentVersion(record)
                .orElseThrow(() -> ApiException.conflict("у записи нет текущей версии: " + goldenKey));
        if (records.hasPendingVersion(entity.id(), record.id(), current.version())) {
            throw ApiException.conflict(
                    "есть запланированная версия; сначала дождитесь активации или отмените её");
        }
        VersionRow entityVersion = metamodel.findVersionById(current.entityVersionId())
                .orElseThrow(() -> new IllegalStateException(
                        "не найдена версия метамодели " + current.entityVersionId()));

        records.updateStatus(entity.id(), record.id(), "archived");
        records.setCurrentRecordActive(entity.id(), record.id(), false);
        outbox.append("Deactivated", entity.code(), goldenKey, current.version(),
                entityVersion.version(), request.request_source_system(), correlationId,
                outbox.snapshot(goldenKey, current.version(), entityVersion.version(), "archived",
                        current.validFrom(), current.validTo(), attributes(current.value(), goldenKey)));
        return new DeactivateResponse(goldenKey, "archived", current.version());
    }

    private Map<String, Object> attributes(String value, String goldenKey) {
        try {
            return mapper.readValue(value, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            throw new ApiException("битый jsonb у записи " + goldenKey);
        }
    }
}
