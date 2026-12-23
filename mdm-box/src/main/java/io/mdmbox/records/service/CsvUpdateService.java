package io.mdmbox.records.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;
import io.mdmbox.metamodel.store.MetamodelRepository.EntityRow;
import io.mdmbox.records.service.UpdateRecordService.UpdateRequest;
import io.mdmbox.records.store.RecordRepository;
import io.mdmbox.records.store.RecordRepository.RecordRow;

/**
 * Массовое обновление записей через CSV.
 *
 * Отличие от импорта-создания: строка адресует запись колонкой golden_key
 * и содержит полный снапшот всех published-атрибутов (PUT-семантика).
 * Пустая ячейка означает отсутствие атрибута; каждая строка пишет новую версию
 * с автором и причиной. Повтор файла идемпотентен через
 * record_change_request_log: версия не создаётся второй раз.
 */
@Service
public class CsvUpdateService {

    public record CsvUpdateResponse(String file, int total, int succeeded, int rejected,
                                    int failed, List<CsvUpdateRowResult> rows) {}

    public record CsvUpdateRowResult(int row, String request_id, String result,
                                     String golden_key, Integer record_version, List<String> errors) {}

    private static final String OPERATION = "UPDATE";
    private static final String KEY_COLUMN = "golden_key";

    private final CsvValues values;
    private final CsvRequestLog requestLog;
    private final MetamodelRepository metamodel;
    private final RecordRepository records;
    private final UpdateRecordService updateRecords;
    private final TransactionTemplate transactions;

    public CsvUpdateService(ObjectMapper mapper, JdbcTemplate jdbc, MetamodelRepository metamodel,
                            RecordRepository records, UpdateRecordService updateRecords,
                            PlatformTransactionManager transactionManager) {
        this.values = new CsvValues(mapper);
        this.requestLog = new CsvRequestLog(jdbc, mapper);
        this.metamodel = metamodel;
        this.records = records;
        this.updateRecords = updateRecords;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public CsvUpdateResponse importCsv(MultipartFile file, String requestSourceSystem, String entityCode,
                                       String author, String changeReason) {
        requireText(requestSourceSystem, "request_source_system");
        requireText(entityCode, "entity_code");
        requireText(author, "author");
        requireText(changeReason, "change_reason");

        EntityRow entity = metamodel.findEntityByCode(entityCode)
                .orElseThrow(() -> ApiException.notFound("сущность " + entityCode));
        var published = metamodel.findPublished(entity.id())
                .orElseThrow(() -> ApiException.conflict(
                        "у сущности нет опубликованной версии: " + entity.code()));
        Map<String, AttributeRow> schema = metamodel.attributesOf(published.id()).stream()
                .collect(Collectors.toMap(AttributeRow::code, Function.identity()));
        if (schema.containsKey(KEY_COLUMN)) {
            throw ApiException.conflict(
                    "атрибут " + KEY_COLUMN + " конфликтует со служебной колонкой golden key");
        }
        String filename = file.getOriginalFilename() == null ? "upload.csv" : file.getOriginalFilename();
        List<CsvUpdateRowResult> report = new ArrayList<>();

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8))) {
            CsvParser parser = new CsvParser(reader);
            List<String> header = parser.readRow();
            if (header == null) {
                throw new ApiException("CSV без заголовка");
            }
            int keyIndex = keyIndex(header, schema.keySet());
            List<String> row;
            int rowNumber = 0;
            while ((row = parser.readRow()) != null) {
                rowNumber++;
                report.add(importRow(entity, requestSourceSystem, author, changeReason, filename,
                        rowNumber, header, keyIndex, row, schema));
            }
        } catch (IOException e) {
            throw new ApiException("не удалось прочитать CSV: " + e.getMessage());
        }

        int rejected = countResults(report, "REJECTED");
        int failed = countResults(report, "ERROR");
        return new CsvUpdateResponse(filename, report.size(), report.size() - rejected - failed,
                rejected, failed, report);
    }

    private CsvUpdateRowResult importRow(EntityRow entity, String requestSourceSystem, String author,
                                         String changeReason, String filename, int rowNumber,
                                         List<String> header, int keyIndex, List<String> row,
                                         Map<String, AttributeRow> schema) {
        String requestId = CsvRequestIds.rowId(filename, rowNumber, header, row);
        if (row.size() != header.size()) {
            return new CsvUpdateRowResult(rowNumber, requestId, "ERROR", null, null,
                    List.of("ожидалось %d колонок, получено %d"
                            .formatted(header.size(), row.size())));
        }
        String goldenKey = row.get(keyIndex).trim();
        Map<String, Object> attributes = new LinkedHashMap<>();
        for (int i = 0; i < header.size(); i++) {
            if (i == keyIndex) {
                continue;
            }
            String value = row.get(i);
            if (!value.isEmpty()) {
                attributes.put(header.get(i), values.typedValue(schema.get(header.get(i)), value));
            }
        }
        try {
            return transactions.execute(status -> updateRow(entity, requestSourceSystem, author, changeReason,
                    requestId, rowNumber, goldenKey, attributes));
        } catch (RuntimeException e) {
            return new CsvUpdateRowResult(rowNumber, requestId, "ERROR",
                    goldenKey.isEmpty() ? null : goldenKey, null,
                    List.of("строка откачена: " + e.getMessage()));
        }
    }

    private CsvUpdateRowResult updateRow(EntityRow entity, String requestSourceSystem, String author,
                                         String changeReason, String requestId, int rowNumber,
                                         String goldenKey, Map<String, Object> attributes) {
        requestLog.lock("csv-update", entity.code(), requestSourceSystem, requestId);
        CsvRequestLog.Entry logged = requestLog.find(OPERATION, requestSourceSystem, requestId, entity.code());
        if (logged != null) {
            if ("OK_UPDATED".equals(logged.result())) {
                return new CsvUpdateRowResult(rowNumber, requestId, "OK_EXISTING",
                        logged.goldenKey(), logged.version(), null);
            }
            return new CsvUpdateRowResult(rowNumber, requestId, "REJECTED",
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
        if (!"active".equals(record.status())) {
            return reject(entity, requestSourceSystem, requestId, rowNumber, goldenKey,
                    List.of("нельзя обновить запись со статусом " + record.status()));
        }
        var current = records.findCurrentVersion(record).orElse(null);
        if (current == null) {
            return reject(entity, requestSourceSystem, requestId, rowNumber, goldenKey,
                    List.of("у записи нет текущей версии: " + goldenKey));
        }

        try {
            var response = updateRecords.apply(entity.code(), goldenKey, new UpdateRequest(
                    current.version(), requestSourceSystem, requestId, author, changeReason, null, attributes));
            requestLog.log(OPERATION, requestSourceSystem, requestId, entity.code(), goldenKey,
                    "OK_UPDATED", response.record_version(), null);
            return new CsvUpdateRowResult(rowNumber, requestId, "OK_UPDATED",
                    goldenKey, response.record_version(), null);
        } catch (ApiException e) {
            return reject(entity, requestSourceSystem, requestId, rowNumber, goldenKey,
                    List.of(e.getMessage()));
        }
    }

    private CsvUpdateRowResult reject(EntityRow entity, String requestSourceSystem, String requestId,
                                      int rowNumber, String goldenKey, List<String> errors) {
        requestLog.log(OPERATION, requestSourceSystem, requestId, entity.code(), goldenKey,
                "REJECTED", null, errors);
        return new CsvUpdateRowResult(rowNumber, requestId, "REJECTED",
                goldenKey.isEmpty() ? null : goldenKey, null, errors);
    }

    private int keyIndex(List<String> header, Set<String> attributeCodes) {
        validateHeader(header);
        Set<String> columns = new HashSet<>(header);
        if (!columns.contains(KEY_COLUMN)) {
            throw new ApiException("в заголовке CSV нужна колонка " + KEY_COLUMN);
        }
        Set<String> missing = new TreeSet<>(attributeCodes);
        missing.removeAll(columns);
        if (!missing.isEmpty()) {
            throw new ApiException("в заголовке CSV не хватает колонок атрибутов: "
                    + String.join(", ", missing));
        }
        Set<String> unknown = new TreeSet<>(columns);
        unknown.remove(KEY_COLUMN);
        unknown.removeAll(attributeCodes);
        if (!unknown.isEmpty()) {
            throw new ApiException("неизвестные колонки в заголовке CSV: "
                    + String.join(", ", unknown));
        }
        return header.indexOf(KEY_COLUMN);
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

    private int countResults(List<CsvUpdateRowResult> report, String result) {
        return (int) report.stream().filter(row -> result.equals(row.result())).count();
    }
}
