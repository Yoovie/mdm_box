package io.mdmbox.metamodel.api;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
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
}
