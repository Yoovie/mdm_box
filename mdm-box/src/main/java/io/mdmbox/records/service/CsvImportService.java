package io.mdmbox.records.service;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.math.BigDecimal;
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

    public record CsvImportResponse(String file, int total, int succeeded, int rejected,
                                    int failed, List<CsvRowResult> rows) {}

    public record CsvRowResult(int row, String source_request_id, String result,
                               String golden_key, List<String> errors) {}

    private record CsvRow(int number, Map<String, Object> attributes) {}

    private final ObjectMapper mapper;
    private final CreateRequestService createRequests;
    private final MetamodelRepository metamodel;
    private final TransactionTemplate transactions;
    private final int chunkSize;

    public CsvImportService(ObjectMapper mapper, CreateRequestService createRequests,
                            MetamodelRepository metamodel, PlatformTransactionManager transactionManager,
                            @Value("${mdm.import.csv.chunk-size:500}") int chunkSize) {
        this.mapper = mapper;
        this.createRequests = createRequests;
        this.metamodel = metamodel;
        this.transactions = new TransactionTemplate(transactionManager);
        this.chunkSize = Math.max(1, chunkSize);
    }

    public CsvImportResponse importCsv(MultipartFile file, String sourceSystem, String entityCode) {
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
                if (values.size() != header.size()) {
                    report.add(errorRow(filename, rowNumber, "ожидалось %d колонок, получено %d"
                            .formatted(header.size(), values.size())));
                    continue;
                }
                chunk.add(new CsvRow(rowNumber, attributesOf(header, values, schema)));
                if (chunk.size() == chunkSize) {
                    importChunk(chunk, filename, sourceSystem, entityCode, report);
                    chunk.clear();
                }
            }
            if (!chunk.isEmpty()) {
                importChunk(chunk, filename, sourceSystem, entityCode, report);
            }
        } catch (IOException e) {
            throw new ApiException("не удалось прочитать CSV: " + e.getMessage());
        }

        int rejected = countResults(report, "REJECTED");
        int failed = countResults(report, "ERROR");
        return new CsvImportResponse(filename, report.size(), report.size() - rejected - failed,
                rejected, failed, report);
    }

    private void importChunk(List<CsvRow> chunk, String filename, String sourceSystem,
                             String entityCode, List<CsvRowResult> report) {
        try {
            List<CsvRowResult> results = transactions.execute(status -> {
                List<CsvRowResult> chunkResults = new ArrayList<>();
                for (CsvRow row : chunk) {
                    String requestId = filename + ":" + row.number();
                    CreateResponse response = createRequests.handle(new CreateRequest(
                            sourceSystem, requestId, entityCode, row.attributes()));
                    chunkResults.add(new CsvRowResult(row.number(), requestId, response.result(),
                            response.golden_key(), response.errors()));
                }
                return chunkResults;
            });
            report.addAll(results);
        } catch (RuntimeException e) {
            for (CsvRow row : chunk) {
                report.add(errorRow(filename, row.number(), "чанк откачен: " + e.getMessage()));
            }
        }
    }

    private Map<String, Object> attributesOf(List<String> header, List<String> values,
                                             Map<String, AttributeRow> schema) {
        Map<String, Object> attributes = new LinkedHashMap<>();
        for (int i = 0; i < header.size(); i++) {
            String value = values.get(i);
            if (!value.isEmpty()) {
                attributes.put(header.get(i), typedValue(schema.get(header.get(i)), value));
            }
        }
        return attributes;
    }

    private Object typedValue(AttributeRow attribute, String value) {
        if (attribute == null) {
            return value;
        }
        try {
            return switch (attribute.dataType()) {
                case "integer" -> Long.valueOf(value);
                case "decimal" -> new BigDecimal(value);
                case "boolean" -> parseBoolean(value);
                case "composed" -> mapper.readValue(value, Map.class);
                default -> value;
            };
        } catch (Exception e) {
            return value;
        }
    }

    private Object parseBoolean(String value) {
        if ("true".equalsIgnoreCase(value) || "false".equalsIgnoreCase(value)) {
            return Boolean.parseBoolean(value);
        }
        return value;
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

    private CsvRowResult errorRow(String filename, int rowNumber, String message) {
        return new CsvRowResult(rowNumber, filename + ":" + rowNumber, "ERROR", null, List.of(message));
    }

    private int countResults(List<CsvRowResult> report, String result) {
        return (int) report.stream().filter(row -> result.equals(row.result())).count();
    }
}
