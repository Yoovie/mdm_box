package io.mdmbox.records.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.EntityRow;
import io.mdmbox.records.service.DeactivationService.DeactivateRequest;
import io.mdmbox.records.store.RecordRepository;
import io.mdmbox.records.store.RecordRepository.RecordRow;

/**
 * Массовая архивация записей через CSV (active -> archived).
 * Строка адресует запись колонкой golden_key; версии и valid-time не меняются.
 * Повтор файла идемпотентен через record_change_request_log и не пишет
 * событие Deactivated второй раз.
 */
@Service
public class CsvDeactivationService {

    public record CsvDeactivationResponse(String file, int total, int succeeded, int rejected,
                                          int failed, List<CsvDeactivationRowResult> rows) {}

    public record CsvDeactivationRowResult(int row, String request_id, String result,
                                           String golden_key, Integer record_version, List<String> errors) {}

    private static final String OPERATION = "DEACTIVATE";
    private static final String KEY_COLUMN = "golden_key";

    private final CsvRequestLog requestLog;
    private final MetamodelRepository metamodel;
    private final RecordRepository records;
    private final DeactivationService deactivations;
    private final TransactionTemplate transactions;

    public CsvDeactivationService(ObjectMapper mapper, JdbcTemplate jdbc,
                                  MetamodelRepository metamodel, RecordRepository records,
                                  DeactivationService deactivations,
                                  PlatformTransactionManager transactionManager) {
        this.requestLog = new CsvRequestLog(jdbc, mapper);
        this.metamodel = metamodel;
        this.records = records;
        this.deactivations = deactivations;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public CsvDeactivationResponse importCsv(MultipartFile file, String requestSourceSystem,
                                             String entityCode, String author, String changeReason) {
        requireText(requestSourceSystem, "request_source_system");
        requireText(entityCode, "entity_code");
        requireText(author, "author");
        requireText(changeReason, "change_reason");

        EntityRow entity = metamodel.findEntityByCode(entityCode)
                .orElseThrow(() -> ApiException.notFound("сущность " + entityCode));
        String filename = file.getOriginalFilename() == null ? "upload.csv" : file.getOriginalFilename();
        List<CsvDeactivationRowResult> report = new ArrayList<>();

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8))) {
            CsvParser parser = new CsvParser(reader);
            List<String> header = parser.readRow();
            if (header == null) {
                throw new ApiException("CSV без заголовка");
            }
            int keyIndex = keyIndex(header);
            List<String> row;
            int rowNumber = 0;
            while ((row = parser.readRow()) != null) {
                rowNumber++;
                report.add(importRow(entity, requestSourceSystem, author, changeReason, filename,
                        rowNumber, header, keyIndex, row));
            }
        } catch (IOException e) {
            throw new ApiException("не удалось прочитать CSV: " + e.getMessage());
        }

        int rejected = countResults(report, "REJECTED");
        int failed = countResults(report, "ERROR");
        return new CsvDeactivationResponse(filename, report.size(), report.size() - rejected - failed,
                rejected, failed, report);
    }

    private CsvDeactivationRowResult importRow(EntityRow entity, String requestSourceSystem, String author,
                                               String changeReason, String filename, int rowNumber,
                                               List<String> header, int keyIndex, List<String> row) {
        String requestId = CsvRequestIds.rowId(filename, rowNumber, header, row);
        if (row.size() != header.size()) {
            return new CsvDeactivationRowResult(rowNumber, requestId, "ERROR", null, null,
                    List.of("ожидалось %d колонок, получено %d"
                            .formatted(header.size(), row.size())));
        }
        String goldenKey = row.get(keyIndex).trim();
        try {
            return transactions.execute(status -> archiveRow(entity, requestSourceSystem, author,
                    changeReason, requestId, rowNumber, goldenKey));
        } catch (RuntimeException e) {
            return new CsvDeactivationRowResult(rowNumber, requestId, "ERROR",
                    goldenKey.isEmpty() ? null : goldenKey, null,
                    List.of("строка откачена: " + e.getMessage()));
        }
    }

    private CsvDeactivationRowResult archiveRow(EntityRow entity, String requestSourceSystem, String author,
                                                String changeReason, String requestId, int rowNumber,
                                                String goldenKey) {
        requestLog.lock("csv-deactivate", entity.code(), requestSourceSystem, requestId);
        CsvRequestLog.Entry logged = requestLog.find(OPERATION, requestSourceSystem, requestId, entity.code());
        if (logged != null) {
            if ("OK_ARCHIVED".equals(logged.result())) {
                return new CsvDeactivationRowResult(rowNumber, requestId, "OK_EXISTING",
                        logged.goldenKey(), logged.version(), null);
            }
            return new CsvDeactivationRowResult(rowNumber, requestId, "REJECTED",
                    logged.goldenKey(), null, logged.errors());
        }
        if (goldenKey.isEmpty()) {
            return reject(entity, requestSourceSystem, requestId, rowNumber, goldenKey,
                    List.of("колонка " + KEY_COLUMN + " обязательна"));
        }

        RecordRow record = records.findByGoldenKeyForUpdate(entity.id(), goldenKey).orElse(null);
        if (record == null) {
            return reject(entity, requestSourceSystem, requestId, rowNumber, goldenKey,
                    List.of("запись " + goldenKey + " не найдена"));
        }

        try {
            var response = deactivations.apply(entity.code(), goldenKey,
                    new DeactivateRequest(requestSourceSystem, requestId, author, changeReason));
            requestLog.log(OPERATION, requestSourceSystem, requestId, entity.code(), goldenKey,
                    "OK_ARCHIVED", response.record_version(), null);
            return new CsvDeactivationRowResult(rowNumber, requestId, "OK_ARCHIVED",
                    goldenKey, response.record_version(), null);
        } catch (ApiException e) {
            return reject(entity, requestSourceSystem, requestId, rowNumber, goldenKey,
                    List.of(e.getMessage()));
        }
    }

    private CsvDeactivationRowResult reject(EntityRow entity, String requestSourceSystem, String requestId,
                                            int rowNumber, String goldenKey, List<String> errors) {
        requestLog.log(OPERATION, requestSourceSystem, requestId, entity.code(), goldenKey,
                "REJECTED", null, errors);
        return new CsvDeactivationRowResult(rowNumber, requestId, "REJECTED",
                goldenKey.isEmpty() ? null : goldenKey, null, errors);
    }

    private int keyIndex(List<String> header) {
        validateHeader(header);
        int index = header.indexOf(KEY_COLUMN);
        if (index < 0) {
            throw new ApiException("в заголовке CSV нужна колонка " + KEY_COLUMN);
        }
        return index;
    }

    private void validateHeader(List<String> header) {
        if (!header.isEmpty() && header.get(0).startsWith("\uFEFF")) {
            header.set(0, header.get(0).substring(1));
        }
        Set<String> codes = new HashSet<>();
        for (String code : header) {
            if (code.isBlank() || !codes.add(code)) {
                throw new ApiException("пустой или повторяющийся код атрибута в заголовке CSV");
            }
        }
    }

    private void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new ApiException(field + " обязателен");
        }
    }

    private int countResults(List<CsvDeactivationRowResult> report, String result) {
        return (int) report.stream().filter(row -> result.equals(row.result())).count();
    }
}
