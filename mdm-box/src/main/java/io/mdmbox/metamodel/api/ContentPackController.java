package io.mdmbox.metamodel.api;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import io.mdmbox.metamodel.service.ContentPackService;
import io.mdmbox.metamodel.service.ContentPackService.ContentPackReport;
import io.mdmbox.metamodel.service.MetamodelService;
import io.mdmbox.metamodel.service.MetamodelService.SharedTypeView;

@RestController
@RequestMapping("/api/metamodel")
public class ContentPackController {

    private final ContentPackService contentPacks;
    private final MetamodelService metamodel;

    public ContentPackController(ContentPackService contentPacks, MetamodelService metamodel) {
        this.contentPacks = contentPacks;
        this.metamodel = metamodel;
    }

    @PostMapping(value = "/content-pack", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ContentPackReport> importPack(@RequestPart("file") MultipartFile file) {
        return ResponseEntity.status(HttpStatus.CREATED).body(contentPacks.importPack(file));
    }

    @GetMapping("/shared-types")
    public List<SharedTypeView> sharedTypes() {
        return metamodel.sharedTypes();
    }

    @PostMapping("/shared-types")
    public ResponseEntity<Map<String, Object>> createSharedType(@RequestBody CreateSharedTypeRequest req) {
        String fields = toJson(req.fields());
        metamodel.createSharedType(req.code(), req.name(), fields);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("code", req.code()));
    }

    @PutMapping("/shared-types/{code}")
    public Map<String, Object> updateSharedType(@PathVariable String code,
                                                @RequestBody CreateSharedTypeRequest req) {
        if (req.code() != null && !req.code().isBlank() && !req.code().equals(code)) {
            throw new io.mdmbox.common.ApiException("код типа в URL и теле запроса не совпадает");
        }
        metamodel.updateSharedType(code, req.name(), toJson(req.fields()));
        return Map.of("code", code);
    }

    @DeleteMapping("/shared-types/{code}")
    public Map<String, Object> deleteSharedType(@PathVariable String code) {
        metamodel.deleteSharedType(code);
        return Map.of("deleted", code);
    }

    @PostMapping("/shared-types/{code}/archive")
    public Map<String, Object> archiveSharedType(@PathVariable String code) {
        metamodel.archiveSharedType(code);
        return Map.of("archived", code);
    }

    @PostMapping("/shared-types/{code}/unarchive")
    public Map<String, Object> unarchiveSharedType(@PathVariable String code) {
        metamodel.unarchiveSharedType(code);
        return Map.of("unarchived", code);
    }

    private String toJson(Object value) {
        if (value == null) throw new io.mdmbox.common.ApiException("fields обязателен");
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(value);
        } catch (Exception e) {
            throw new io.mdmbox.common.ApiException("невалидный JSON в поле fields");
        }
    }

    @GetMapping("/enum-types")
    public List<MetamodelService.EnumTypeView> enumTypes() {
        return metamodel.enumTypesView();
    }

    @PostMapping("/enum-types")
    public ResponseEntity<Map<String, Object>> createEnumType(@RequestBody CreateEnumTypeRequest req) {
        metamodel.createEnumType(req.code(), req.name(), req.options());
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("code", req.code()));
    }

    @PutMapping("/enum-types/{code}")
    public Map<String, Object> updateEnumType(@PathVariable String code,
                                              @RequestBody CreateEnumTypeRequest req) {
        if (req.code() != null && !req.code().isBlank() && !req.code().equals(code)) {
            throw new io.mdmbox.common.ApiException("код перечисления в URL и теле запроса не совпадает");
        }
        metamodel.updateEnumType(code, req.name(), req.options());
        return Map.of("code", code);
    }

    @DeleteMapping("/enum-types/{code}")
    public Map<String, Object> deleteEnumType(@PathVariable String code) {
        metamodel.deleteEnumType(code);
        return Map.of("deleted", code);
    }

    @PostMapping("/enum-types/{code}/archive")
    public Map<String, Object> archiveEnumType(@PathVariable String code) {
        metamodel.archiveEnumType(code);
        return Map.of("archived", code);
    }

    @PostMapping("/enum-types/{code}/unarchive")
    public Map<String, Object> unarchiveEnumType(@PathVariable String code) {
        metamodel.unarchiveEnumType(code);
        return Map.of("unarchived", code);
    }

    public record CreateSharedTypeRequest(String code, String name, List<Map<String, Object>> fields) {}
    public record CreateEnumTypeRequest(String code, String name, List<String> options) {}
}
