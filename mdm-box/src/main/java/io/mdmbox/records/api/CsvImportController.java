package io.mdmbox.records.api;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import io.mdmbox.records.service.CsvDeactivationService;
import io.mdmbox.records.service.CsvDeactivationService.CsvDeactivationResponse;
import io.mdmbox.records.service.CsvImportService;
import io.mdmbox.records.service.CsvImportService.CsvImportResponse;
import io.mdmbox.records.service.CsvUpdateService;
import io.mdmbox.records.service.CsvUpdateService.CsvUpdateResponse;

@RestController
@RequestMapping("/api/records/import")
public class CsvImportController {

    private final CsvImportService imports;
    private final CsvUpdateService updates;
    private final CsvDeactivationService deactivations;

    public CsvImportController(CsvImportService imports, CsvUpdateService updates,
                               CsvDeactivationService deactivations) {
        this.imports = imports;
        this.updates = updates;
        this.deactivations = deactivations;
    }

    @PostMapping(value = "/csv", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public CsvImportResponse importCsv(@RequestPart("file") MultipartFile file,
                                       @RequestParam String source_system,
                                       @RequestParam String entity_code) {
        return imports.importCsv(file, source_system, entity_code);
    }

    @PostMapping(value = "/csv/updates", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public CsvUpdateResponse importCsvUpdates(@RequestPart("file") MultipartFile file,
                                              @RequestParam String source_system,
                                              @RequestParam String entity_code,
                                              @RequestParam String author,
                                              @RequestParam String change_reason) {
        return updates.importCsv(file, source_system, entity_code, author, change_reason);
    }

    @PostMapping(value = "/csv/deactivations", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public CsvDeactivationResponse importCsvDeactivations(
            @RequestPart("file") MultipartFile file,
            @RequestParam String source_system,
            @RequestParam String entity_code,
            @RequestParam String author,
            @RequestParam String change_reason) {
        return deactivations.importCsv(file, source_system, entity_code, author, change_reason);
    }
}
