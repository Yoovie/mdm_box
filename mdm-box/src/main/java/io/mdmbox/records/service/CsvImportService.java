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
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;
import io.mdmbox.metamodel.store.MetamodelRepository.EntityRow;
import io.mdmbox.metamodel.store.MetamodelRepository.VersionRow;
import io.mdmbox.records.service.CreateRequestService.CreateRequest;
import io.mdmbox.records.service.CreateRequestService.CreateResponse;

@Service
public class CsvImportService {

    public record CsvImportResponse(String file, int total, int succeeded, int pending,
                                    int rejected, int failed, List<CsvRowResult> rows) {}

    public record CsvRowResult(int row, String request_id, String result,
                               String golden_key, List<String> errors) {}

    private record CsvRow(int number, String requestId, Map<String, Object> attributes) {}

    private final CsvValues csvValues;
    private final CreateRequestService createRequests;
    private final MetamodelRepository metamodel;
    private final TransactionTemplate transactions;
    private final int chunkSize;

    public CsvImportService(ObjectMapper mapper, CreateRequestService createRequests,
                            MetamodelRepository metamodel, PlatformTransactionManager transactionManager,
                            @Value("${mdm.import.csv.chunk-size:500}") int chunkSize) {
        this.csvValues = new CsvValues(mapper);
        this.createRequests = createRequests;
        this.metamodel = metamodel;
        this.transactions = new TransactionTemplate(transactionManager);
        this.chunkSize = Math.max(1, chunkSize);
    }

    public CsvImportResponse importCsv(MultipartFile file, String requestSourceSystem,
                                       String entityCode) {
        EntityRow entity = metamodel.findEntityByCode(entityCode)
                .orElseThrow(() -> ApiException.notFound("сущность " + entityCode));
        VersionRow published = metamodel.findPublished(entity.id())
                .orElseThrow(() -> ApiException.conflict(
                        "у сущности нет опубликованной версии: " + entity.code()));
        Map<String, AttributeRow> schema = metamodel.attributesOf(published.id()).stream()
                .collect(Collectors.toMap(AttributeRow::code, Function.identity()));
        String filename = file.getOriginalFilename() == null ? "upload.csv" : file.getOriginalFilename();
        List<CsvRowResult> report = new ArrayList<>();

        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8))) {
            CsvParser parser = new CsvParser(reader);
            List<String> header = parser.readRow();
            if (header == null) {
                throw new ApiException("CSV без заголовка");
            }
            validateHeader(header);
            List<CsvRow> chunk = new ArrayList<>();
            int rowNumber = 0;
            List<String> values;
            while ((values = parser.readRow()) != null) {
                rowNumber++;
                String requestId = CsvRequestIds.rowId(filename, rowNumber, header, values);
                if (values.size() != header.size()) {
                    report.add(errorRow(requestId, rowNumber, "ожидалось %d колонок, получено %d"
                            .formatted(header.size(), values.size())));
                    continue;
                }
                chunk.add(new CsvRow(rowNumber, requestId, attributesOf(header, values, schema)));
                if (chunk.size() == chunkSize) {
                    importChunk(chunk, requestSourceSystem, entityCode, report);
                    chunk.clear();
                }
            }
            if (!chunk.isEmpty()) {
                importChunk(chunk, requestSourceSystem, entityCode, report);
            }
        } catch (IOException e) {
            throw new ApiException("не удалось прочитать CSV: " + e.getMessage());
        }

        int pending = countResults(report, "PENDING");
        int rejected = countResults(report, "REJECTED");
        int failed = countResults(report, "ERROR");
        return new CsvImportResponse(filename, report.size(),
                report.size() - pending - rejected - failed, pending, rejected, failed, report);
    }

    /**
     * Каждая строка выполняется в собственной транзакции: ошибка одной строки
     * не откатывает соседние строки и уже поставленные PENDING-заявки.
     */
    private void importChunk(List<CsvRow> chunk, String requestSourceSystem,
                             String entityCode, List<CsvRowResult> report) {
        for (CsvRow row : chunk) {
            try {
                CsvRowResult result = transactions.execute(status -> {
                    CreateResponse response = createRequests.handle(new CreateRequest(
                            requestSourceSystem, row.requestId(), entityCode, row.attributes()));
                    return new CsvRowResult(row.number(), row.requestId(), response.result(),
                            response.golden_key(), response.errors());
                });
                report.add(result);
            } catch (RuntimeException e) {
                report.add(errorRow(row.requestId(), row.number(),
                        "строка откачена: " + e.getMessage()));
            }
        }
    }

    private Map<String, Object> attributesOf(List<String> header, List<String> values,
                                             Map<String, AttributeRow> schema) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        for (int i = 0; i < header.size(); i++) {
            String value = values.get(i);
            if (!value.isEmpty()) {
                attributes.put(header.get(i), csvValues.typedValue(schema.get(header.get(i)), value));
            }
        }
        return attributes;
    }

    private void validateHeader(List<String> header) {
        if (!header.isEmpty() && header.get(0).startsWith("﻿")) {
            header.set(0, header.get(0).substring(1));
        }
        Set<String> codes = new HashSet<>();
        for (String code : header) {
            if (code.isBlank() || !codes.add(code)) {
                throw new ApiException("пустой или повторяющийся код атрибута в заголовке CSV");
            }
        }
    }

    private CsvRowResult errorRow(String requestId, int rowNumber, String message) {
        return new CsvRowResult(rowNumber, requestId, "ERROR", null, List.of(message));
    }

    private int countResults(List<CsvRowResult> report, String result) {
        return (int) report.stream().filter(row -> result.equals(row.result())).count();
    }
}
