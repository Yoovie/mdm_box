package io.mdmbox.records.api;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;
import io.mdmbox.metamodel.store.MetamodelRepository.EntityRow;
import io.mdmbox.records.service.AttributeMasker;
import io.mdmbox.records.service.CreateRequestService;
import io.mdmbox.records.service.CreateRequestService.CreateRequest;
import io.mdmbox.records.service.CreateRequestService.CreateResponse;
import io.mdmbox.records.service.DeactivationService;
import io.mdmbox.records.service.DeactivationService.DeactivateRequest;
import io.mdmbox.records.service.DeactivationService.DeactivateResponse;
import io.mdmbox.records.service.UpdateRecordService;
import io.mdmbox.records.service.UpdateRecordService.UpdateRequest;
import io.mdmbox.records.service.UpdateRecordService.UpdateResponse;
import io.mdmbox.records.store.RecordRepository;
import io.mdmbox.records.store.RecordRepository.RecordListRow;
import io.mdmbox.records.store.RecordRepository.RecordRow;
import io.mdmbox.records.store.RecordRepository.VersionRow;

@RestController
@RequestMapping("/api/records")
public class RecordController {

    private static final Set<String> LIST_PARAMETERS = Set.of("limit", "cursor", "status");
    private static final Set<String> RECORD_STATUSES = Set.of("active", "archived", "merged_away");

    public record RecordListItem(String golden_key, String status, int version,
                                 String valid_from, JsonNode attributes) {}
    public record RecordListResponse(List<RecordListItem> items, Long next_cursor) {}
    public record RecordVersionItem(int version, String valid_from, String valid_to,
                                    String workflow_status, String state,
                                    long entity_version_id, String author, String change_reason,
                                    JsonNode attributes) {}

    private final CreateRequestService createRequests;
    private final UpdateRecordService updateRecords;
    private final DeactivationService deactivations;
    private final RecordRepository records;
    private final MetamodelRepository metamodel;
    private final AttributeMasker masker;
    private final ObjectMapper mapper;

    public RecordController(CreateRequestService createRequests, UpdateRecordService updateRecords,
                            DeactivationService deactivations,
                            RecordRepository records, MetamodelRepository metamodel,
                            AttributeMasker masker, ObjectMapper mapper) {
        this.createRequests = createRequests;
        this.updateRecords = updateRecords;
        this.deactivations = deactivations;
        this.records = records;
        this.metamodel = metamodel;
        this.masker = masker;
        this.mapper = mapper;
    }

    /** ADR-005: единственная точка создания записей. */
    @PostMapping("/create-request")
    public ResponseEntity<CreateResponse> createRequest(@RequestBody CreateRequest request) {
        CreateResponse response = createRequests.handle(request);
        HttpStatus status = switch (response.result()) {
            case "OK_NEW" -> HttpStatus.CREATED;
            case "REJECTED" -> HttpStatus.UNPROCESSABLE_ENTITY;
            default -> HttpStatus.OK;
        };
        return ResponseEntity.status(status).body(response);
    }

    @PutMapping("/{entity}/{goldenKey}")
    public UpdateResponse update(@PathVariable String entity,
                                 @PathVariable String goldenKey,
                                 @RequestBody UpdateRequest request) {
        return updateRecords.handle(entity, goldenKey, request);
    }

    /** Частичное обновление: отсутствующие атрибуты не меняются, явный null очищает поле. */
    @PatchMapping("/{entity}/{goldenKey}")
    public UpdateResponse patch(@PathVariable String entity,
                                @PathVariable String goldenKey,
                                @RequestBody UpdateRequest request) {
        return updateRecords.handlePatch(entity, goldenKey, request);
    }

    @DeleteMapping("/{entity}/{goldenKey}/versions/{version}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelScheduledVersion(@PathVariable String entity,
                                       @PathVariable String goldenKey,
                                       @PathVariable int version) {
        updateRecords.cancelScheduledVersion(entity, goldenKey, version);
    }

    /** Деактивация записи: active -> archived без создания новой версии. */
    @PostMapping("/{entity}/{goldenKey}/deactivate")
    public DeactivateResponse deactivate(@PathVariable String entity,
                                         @PathVariable String goldenKey,
                                         @RequestBody DeactivateRequest request) {
        return deactivations.handle(entity, goldenKey, request);
    }

    @GetMapping("/{entity}")
    public RecordListResponse list(@PathVariable String entity,
                                   @RequestParam(defaultValue = "50") int limit,
                                   @RequestParam(required = false) Long cursor,
                                   @RequestParam(required = false) String status,
                                   @RequestParam Map<String, String> query) {
        EntityRow entityRow = metamodel.findEntityByCode(entity)
                .orElseThrow(() -> ApiException.notFound("сущность " + entity));
        if (status != null && !status.isBlank() && !RECORD_STATUSES.contains(status)) {
            throw new ApiException("неизвестный статус записи: " + status);
        }
        List<AttributeRow> schema = metamodel.findPublished(entityRow.id())
                .map(version -> metamodel.attributesOf(version.id())).orElse(List.of());
        Map<String, String> attributeFilters = new LinkedHashMap<>();
        for (var parameter : query.entrySet()) {
            if (LIST_PARAMETERS.contains(parameter.getKey())) {
                continue;
            }
            boolean indexed = schema.stream().anyMatch(attribute -> attribute.code().equals(parameter.getKey())
                    && (attribute.matchKey() || attribute.uniquePerEntity()));
            if (!indexed) {
                throw new ApiException("атрибут не индексирован: " + parameter.getKey());
            }
            attributeFilters.put(parameter.getKey(), parameter.getValue());
        }
        int effectiveLimit = Math.max(1, Math.min(limit, 200));
        List<RecordListRow> rows = records.findRecords(entityRow.id(), effectiveLimit + 1, cursor,
                status == null || status.isBlank() ? null : status, attributeFilters);
        boolean hasMore = rows.size() > effectiveLimit;
        List<RecordListRow> page = hasMore ? rows.subList(0, effectiveLimit) : rows;
        Map<Long, List<AttributeRow>> schemas = metamodel.attributesOfVersions(
                page.stream().map(RecordListRow::entityVersionId).toList());
        List<RecordListItem> items = page.stream()
                .map(row -> new RecordListItem(row.goldenKey(), row.status(), row.version(),
                        row.validFrom(), masker.mask(readAttributes(row.value(), row.goldenKey()),
                                schemas.getOrDefault(row.entityVersionId(), List.of()))))
                .toList();
        Long nextCursor = hasMore ? page.get(page.size() - 1).id() : null;
        return new RecordListResponse(items, nextCursor);
    }

    @GetMapping("/{entity}/{goldenKey}/versions")
    public List<RecordVersionItem> versions(@PathVariable String entity, @PathVariable String goldenKey) {
        RecordRow record = findRecord(entity, goldenKey);
        return records.findVersionHistory(record.entityId(), record.id()).stream()
                .map(version -> new RecordVersionItem(version.version(), version.validFrom(), version.validTo(),
                        version.workflowStatus(),
                        versionState(version.workflowStatus(), version.cancelledAt(), version.current(),
                                version.validFrom()),
                        version.entityVersionId(), version.author(), version.changeReason(),
                        readMaskedAttributes(version.value(), goldenKey, version.entityVersionId())))
                .toList();
    }

    /** Текущая версия записи по golden key. */
    @GetMapping("/{entity}/{goldenKey}")
    public Map<String, Object> getCurrent(@PathVariable String entity,
                                          @PathVariable String goldenKey) {
        RecordRow record = findRecord(entity, goldenKey);
        VersionRow version = records.findCurrentVersion(record)
                .orElseThrow(() -> ApiException.notFound("текущая версия записи " + goldenKey));
        return toResponse(record, version);
    }

    /** As-of чтение (ADR-006): версия, действовавшая на указанный момент.
     *  Формат: ISO-8601, напр. 2026-03-01T00:00:00Z. */
    @GetMapping(value = "/{entity}/{goldenKey}", params = "asOf")
    public Map<String, Object> getAsOf(@PathVariable String entity,
                                       @PathVariable String goldenKey,
                                       @RequestParam String asOf) {
        try {
            OffsetDateTime.parse(asOf);
        } catch (DateTimeParseException e) {
            throw new ApiException("asOf должен быть ISO-8601 с часовым поясом: " + asOf);
        }
        RecordRow record = findRecord(entity, goldenKey);
        VersionRow version = records.findVersionAsOf(record, asOf)
                .orElseThrow(() -> ApiException.notFound(
                        "версия записи %s на момент %s".formatted(goldenKey, asOf)));
        return toResponse(record, version);
    }

    private RecordRow findRecord(String entityCode, String goldenKey) {
        EntityRow entity = metamodel.findEntityByCode(entityCode)
                .orElseThrow(() -> ApiException.notFound("сущность " + entityCode));
        return records.findByGoldenKey(entity.id(), goldenKey)
                .orElseThrow(() -> ApiException.notFound("запись " + goldenKey));
    }

    private Map<String, Object> toResponse(RecordRow record, VersionRow version) {
        return Map.of(
                "golden_key", record.goldenKey(),
                "record_status", record.status(),
                "version", version.version(),
                "workflow_status", version.workflowStatus(),
                "state", versionState(version.workflowStatus(), version.cancelledAt(), version.current(),
                        version.validFrom()),
                "entity_version_id", version.entityVersionId(),
                "valid_from", version.validFrom(),
                "valid_to", version.validTo(),
                "attributes", readMaskedAttributes(version.value(), record.goldenKey(), version.entityVersionId()));
    }

    private String versionState(String workflowStatus, String cancelledAt, boolean current,
                                String validFrom) {
        if (cancelledAt != null) {
            return "cancelled";
        }
        if (workflowStatus != null && !"approved".equals(workflowStatus)) {
            return workflowStatus;
        }
        if (current) {
            return "current";
        }
        try {
            String normalized = validFrom.replace(' ', 'T')
                    .replaceFirst("([+-]\\d{2})$", "$1:00");
            return OffsetDateTime.parse(normalized).toInstant().isAfter(Instant.now())
                    ? "planned" : "expired";
        } catch (RuntimeException e) {
            return "expired";
        }
    }

    private JsonNode readMaskedAttributes(String value, String goldenKey, long entityVersionId) {
        return masker.mask(readAttributes(value, goldenKey), metamodel.attributesOf(entityVersionId));
    }

    private JsonNode readAttributes(String value, String goldenKey) {
        try {
            return mapper.readTree(value);
        } catch (Exception e) {
            throw new ApiException("битый jsonb у записи " + goldenKey);
        }
    }
}
