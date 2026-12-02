package io.mdmbox.records.api;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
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
import io.mdmbox.metamodel.store.MetamodelRepository.EntityRow;
import io.mdmbox.records.service.CreateRequestService;
import io.mdmbox.records.service.CreateRequestService.CreateRequest;
import io.mdmbox.records.service.CreateRequestService.CreateResponse;
import io.mdmbox.records.service.UpdateRecordService;
import io.mdmbox.records.service.UpdateRecordService.UpdateRequest;
import io.mdmbox.records.service.UpdateRecordService.UpdateResponse;
import io.mdmbox.records.store.RecordRepository;
import io.mdmbox.records.store.RecordRepository.RecordRow;
import io.mdmbox.records.store.RecordRepository.VersionRow;

@RestController
@RequestMapping("/api/records")
public class RecordController {

    private final CreateRequestService createRequests;
    private final UpdateRecordService updateRecords;
    private final RecordRepository records;
    private final MetamodelRepository metamodel;
    private final ObjectMapper mapper;

    public RecordController(CreateRequestService createRequests, UpdateRecordService updateRecords,
                            RecordRepository records, MetamodelRepository metamodel,
                            ObjectMapper mapper) {
        this.createRequests = createRequests;
        this.updateRecords = updateRecords;
        this.records = records;
        this.metamodel = metamodel;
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

    @DeleteMapping("/{entity}/{goldenKey}/versions/{version}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelScheduledVersion(@PathVariable String entity,
                                       @PathVariable String goldenKey,
                                       @PathVariable int version) {
        updateRecords.cancelScheduledVersion(entity, goldenKey, version);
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
        JsonNode attributes;
        try {
            attributes = mapper.readTree(version.value());
        } catch (Exception e) {
            throw new ApiException("битый jsonb у записи " + record.goldenKey());
        }
        return Map.of(
                "golden_key", record.goldenKey(),
                "record_status", record.status(),
                "version", version.version(),
                "entity_version_id", version.entityVersionId(),
                "valid_from", version.validFrom(),
                "valid_to", version.validTo(),
                "attributes", attributes);
    }
}
