package io.mdmbox.records.api;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;
import io.mdmbox.records.service.AttributeMasker;
import io.mdmbox.records.service.StewardService;
import io.mdmbox.records.store.PendingRequestRepository.PendingRequestRow;

@RestController
@RequestMapping("/api/steward/pending-requests")
public class StewardController {

    public record DecisionRequest(String author, String reason) {}
    public record ReplaceKeyRequest(String author, String reason, Object new_value) {}

    private final StewardService steward;
    private final MetamodelRepository metamodel;
    private final AttributeMasker masker;
    private final ObjectMapper mapper;

    public StewardController(StewardService steward, MetamodelRepository metamodel,
                             AttributeMasker masker, ObjectMapper mapper) {
        this.steward = steward;
        this.metamodel = metamodel;
        this.masker = masker;
        this.mapper = mapper;
    }

    @GetMapping
    public List<PendingRequestRow> list(@RequestParam(required = false) String status,
                                        @RequestParam(defaultValue = "100") int limit) {
        Map<String, Optional<List<AttributeRow>>> schemas = new HashMap<>();
        return steward.list(status == null || status.isBlank() ? "pending" : status, limit).stream()
                .map(row -> masked(row, schemas))
                .toList();
    }

    @PostMapping("/{id}/reactivate")
    public PendingRequestRow reactivate(@PathVariable UUID id, @RequestBody DecisionRequest request) {
        return masked(steward.reactivate(id, request.author(), request.reason()), new HashMap<>());
    }

    @PostMapping("/{id}/replace-key")
    public PendingRequestRow replaceKey(@PathVariable UUID id, @RequestBody ReplaceKeyRequest request) {
        return masked(steward.replaceKey(id, request.author(), request.reason(), request.new_value()),
                new HashMap<>());
    }

    @PostMapping("/{id}/cancel-planned-accept-create")
    public PendingRequestRow cancelPlannedAcceptCreate(@PathVariable UUID id,
                                                       @RequestBody DecisionRequest request) {
        return masked(steward.cancelPlannedAcceptCreate(
                id, request.author(), request.reason()), new HashMap<>());
    }

    @PostMapping("/{id}/reject")
    public PendingRequestRow reject(@PathVariable UUID id, @RequestBody DecisionRequest request) {
        return masked(steward.reject(id, request.author(), request.reason()), new HashMap<>());
    }

    private PendingRequestRow masked(PendingRequestRow row,
                                     Map<String, Optional<List<AttributeRow>>> schemas) {
        return new PendingRequestRow(row.id(), row.requestSourceSystem(), row.requestId(),
                row.entityCode(), maskedAttributes(row, schemas), row.matchedGoldenKey(),
                row.matchedAttributeCode(), row.conflictType(), row.status(), row.resolution(),
                row.resultGoldenKey(), row.author(), row.reason(), row.createdAt(), row.resolvedAt());
    }

    private String maskedAttributes(PendingRequestRow row,
                                    Map<String, Optional<List<AttributeRow>>> schemas) {
        if (row.attributes() == null) {
            return null;
        }
        Optional<List<AttributeRow>> schema = schemas.computeIfAbsent(row.entityCode(), code ->
                metamodel.findEntityByCode(code)
                        .flatMap(entity -> metamodel.findPublished(entity.id()))
                        .map(version -> metamodel.attributesOf(version.id())));
        if (schema.isEmpty()) {
            return null;
        }
        try {
            JsonNode attributes = mapper.readTree(row.attributes());
            return mapper.writeValueAsString(masker.mask(attributes, schema.get()));
        } catch (Exception e) {
            throw new ApiException("битый JSON attributes у заявки " + row.id());
        }
    }
}
