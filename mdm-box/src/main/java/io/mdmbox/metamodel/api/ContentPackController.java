package io.mdmbox.metamodel.api;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import io.mdmbox.metamodel.service.ContentPackService;
import io.mdmbox.metamodel.service.ContentPackService.ContentPackReport;
import io.mdmbox.metamodel.service.MetamodelService;
import io.mdmbox.metamodel.store.MetamodelRepository.SharedTypeRow;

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
    public List<SharedTypeRow> sharedTypes() {
        return metamodel.sharedTypes();
    }

    @PostMapping("/shared-types")
    public ResponseEntity<Map<String, Object>> createSharedType(@RequestBody CreateSharedTypeRequest req) {
        String fields = toJson(req.fields());
        metamodel.createSharedType(req.code(), req.name(), fields);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("code", req.code()));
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

    public record CreateSharedTypeRequest(String code, String name, List<Map<String, Object>> fields) {}
    public record CreateEnumTypeRequest(String code, String name, List<String> options) {}
}
