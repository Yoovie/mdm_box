package io.mdmbox.records.api;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import io.mdmbox.records.service.CsvImportService;
import io.mdmbox.records.service.CsvImportService.CsvImportResponse;

@RestController
@RequestMapping("/api/records/import")
public class CsvImportController {

    private final CsvImportService imports;

    public CsvImportController(CsvImportService imports) {
        this.imports = imports;
    }

    @PostMapping(value = "/csv", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public CsvImportResponse importCsv(@RequestPart("file") MultipartFile file,
                                       @RequestParam String source_system,
                                       @RequestParam String entity_code) {
        return imports.importCsv(file, source_system, entity_code);
    }
}
