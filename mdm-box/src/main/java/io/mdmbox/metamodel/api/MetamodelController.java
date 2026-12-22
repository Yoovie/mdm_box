package io.mdmbox.metamodel.api;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.service.MetamodelService;
import io.mdmbox.metamodel.service.MetamodelService.AttributeSpec;
import io.mdmbox.metamodel.service.MetamodelService.EntityVersionHistory;
import io.mdmbox.metamodel.service.MetamodelService.EntityView;

@RestController
@RequestMapping("/api/metamodel/entities")
public class MetamodelController {

    private final MetamodelService service;
    private final ObjectMapper mapper;

    public MetamodelController(MetamodelService service, ObjectMapper mapper) {
        this.service = service;
        this.mapper = mapper;
    }

    @GetMapping
    public List<EntityView> list() {
        return service.list();
    }

    @PostMapping
    public ResponseEntity<Map<String, Object>> createEntity(@RequestBody CreateEntityRequest req) {
        service.createEntity(req.code(), req.name(), req.kind(), req.key_prefix());
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("code", req.code()));
    }

    @PostMapping("/{code}/draft")
    public ResponseEntity<Map<String, Object>> createDraft(@PathVariable String code) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(Map.of("version", service.createDraft(code)));
    }

    @PutMapping("/{code}/draft")
    public Map<String, Object> saveDraft(@PathVariable String code,
                                         @RequestBody SaveDraftRequest req) {
        List<AttributeSpec> specs = (req.attributes() == null ? List.<AttributeRequest>of() : req.attributes())
                .stream()
                .map(attribute -> new AttributeSpec(
                        attribute.code(), attribute.name(), attribute.data_type(),
                        attribute.required(), attribute.match_key(), attribute.unique_per_entity(),
                        attribute.personal_data(), attribute.multiple(),
                        toJson(attribute.ref_targets()), toJson(attribute.enum_options()),
                        attribute.enum_type(), attribute.composed_type(), toJson(attribute.validation()),
                        attribute.masking_policy(), toJson(attribute.masking_fields())))
                .toList();
        return Map.of("version", service.saveDraft(code, specs));
    }

    @DeleteMapping("/{code}/draft")
    public Map<String, Object> deleteDraft(@PathVariable String code) {
        return Map.of("deleted_version", service.deleteDraft(code));
    }

    @PostMapping("/{code}/attributes")
    public ResponseEntity<Map<String, Object>> addAttribute(@PathVariable String code,
                                                            @RequestBody AttributeRequest req) {
        service.addAttribute(code, new AttributeSpec(
                req.code(), req.name(), req.data_type(),
                req.required(), req.match_key(), req.unique_per_entity(), req.personal_data(), req.multiple(),
                toJson(req.ref_targets()), toJson(req.enum_options()),
                req.enum_type(), req.composed_type(), toJson(req.validation()),
                req.masking_policy(), toJson(req.masking_fields())));
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("added", req.code()));
    }

    @PutMapping("/{code}/draft/attributes/{attrCode}")
    public Map<String, Object> updateAttribute(@PathVariable String code, @PathVariable String attrCode,
                                               @RequestBody AttributeRequest req) {
        service.updateAttribute(code, attrCode, new AttributeSpec(
                req.code(), req.name(), req.data_type(),
                req.required(), req.match_key(), req.unique_per_entity(), req.personal_data(), req.multiple(),
                toJson(req.ref_targets()), toJson(req.enum_options()),
                req.enum_type(), req.composed_type(), toJson(req.validation()),
                req.masking_policy(), toJson(req.masking_fields())));
        return Map.of("updated", attrCode);
    }

    @DeleteMapping("/{code}/draft/attributes/{attrCode}")
    public Map<String, Object> deleteAttribute(@PathVariable String code, @PathVariable String attrCode) {
        service.deleteAttribute(code, attrCode);
        return Map.of("deleted", attrCode);
    }

    @PostMapping("/{code}/publish")
    public Map<String, Object> publish(@PathVariable String code) {
        var report = service.publishDetails(code);
        return Map.of("published_version", report.publishedVersion(),
                "dq_tasks_created", report.dqTasksCreated());
    }

    @GetMapping("/{code}/versions")
    public List<EntityVersionHistory> versions(@PathVariable String code) {
        return service.versions(code);
    }

    @GetMapping("/{code}")
    public Map<String, Object> describe(@PathVariable String code) {
        return service.describe(code);
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new ApiException("невалидный JSON в поле: " + e.getMessage());
        }
    }

    public record CreateEntityRequest(String code, String name, String kind, String key_prefix) {}

    public record SaveDraftRequest(List<AttributeRequest> attributes) {}

    public record AttributeRequest(String code, String name, String data_type,
                                   boolean required, boolean match_key,
                                   boolean unique_per_entity, boolean personal_data, boolean multiple,
                                   List<String> ref_targets, List<String> enum_options,
                                   String enum_type, String composed_type, Map<String, Object> validation,
                                   String masking_policy, List<String> masking_fields) {}
}
