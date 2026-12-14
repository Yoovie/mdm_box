package io.mdmbox.records.api;

import java.nio.charset.StandardCharsets;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.mdmbox.records.service.RecordExportService;
import io.mdmbox.records.service.RecordExportService.CsvFile;
import io.mdmbox.records.service.RecordExportService.ExportRequest;

@RestController
@RequestMapping("/api/records/export")
public class RecordExportController {

    private static final MediaType CSV = new MediaType("text", "csv", StandardCharsets.UTF_8);

    private final RecordExportService exports;

    public RecordExportController(RecordExportService exports) {
        this.exports = exports;
    }

    @PostMapping(value = "/{entity}", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = "text/csv")
    public ResponseEntity<byte[]> export(@PathVariable String entity,
                                         @RequestBody(required = false) ExportRequest request) {
        CsvFile file = exports.export(entity, request);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + file.filename() + "\"")
                .header("X-Export-Rows", String.valueOf(file.rows()))
                .contentType(CSV)
                .body(file.content());
    }
}
