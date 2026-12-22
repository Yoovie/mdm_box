package io.mdmbox.records.service;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;
import io.mdmbox.metamodel.store.MetamodelRepository.EntityRow;
import io.mdmbox.records.store.RecordRepository;

/**
 * Экспорт записей и версий в CSV.
 *
 * Режимы: current — одна строка на текущую версию записи, versions — одна
 * строка на каждую версию. Записи выбираются по статусу и/или списку
 * golden key. Маскирование применяется на чтении, как и в остальных API.
 */
@Service
public class RecordExportService {

    public record ExportRequest(String status, List<String> goldenKeys, String mode) {}

    public record CsvFile(String filename, byte[] content, int rows) {}

    private static final Set<String> STATUSES = Set.of("active", "merged_away", "archived");
    private static final DateTimeFormatter FILE_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");
    private static final int PAGE_SIZE = 500;

    private record SelectedRecord(long id, String goldenKey, String status, Integer version,
                                  Long entityVersionId, String validFrom, String value) {}

    private record ExportRow(String goldenKey, String status, int version, Integer entityVersion,
                             String validFrom, String validTo, String author, String changeReason,
                             String createdAt, JsonNode attributes, List<AttributeRow> schema) {}

    private final ObjectMapper mapper;
    private final MetamodelRepository metamodel;
    private final RecordRepository records;
    private final AttributeMasker masker;
    private final int maxRows;

    public RecordExportService(ObjectMapper mapper, MetamodelRepository metamodel,
                               RecordRepository records, AttributeMasker masker,
                               @Value("${mdm.export.max-rows:10000}") int maxRows) {
        this.mapper = mapper;
        this.metamodel = metamodel;
        this.records = records;
        this.masker = masker;
        this.maxRows = Math.max(1, maxRows);
    }

    public CsvFile export(String entityCode, ExportRequest request) {
        EntityRow entity = metamodel.findEntityByCode(entityCode)
                .orElseThrow(() -> ApiException.notFound("сущность " + entityCode));
        String mode = normalizeMode(request == null ? null : request.mode());
        String status = normalizeStatus(request == null ? null : request.status());
        List<String> keys = normalizeKeys(request == null ? null : request.goldenKeys());

        List<SelectedRecord> selected = select(entity, status, keys);
        List<ExportRow> rows = "versions".equals(mode)
                ? versionRows(entity, selected)
                : currentRows(selected);
        if (rows.size() > maxRows) {
            throw ApiException.unprocessable("слишком много строк для экспорта: " + rows.size()
                    + "; сузьте фильтр или список golden key (лимит " + maxRows + ")");
        }
        byte[] content = toCsv(rows, "versions".equals(mode));
        String filename = "%s_%s_%s.csv".formatted(entity.code(), mode,
                FILE_TIMESTAMP.format(LocalDateTime.now()));
        return new CsvFile(filename, content, rows.size());
    }

    private List<SelectedRecord> select(EntityRow entity, String status, List<String> keys) {
        List<SelectedRecord> selected = keys.isEmpty()
                ? selectByStatus(entity.id(), status)
                : selectByKeys(entity.id(), status, keys);
        if (selected.size() > maxRows) {
            throw ApiException.unprocessable("слишком много записей: " + selected.size()
                    + "; сузьте фильтр или список golden key (лимит " + maxRows + ")");
        }
        return selected;
    }

    private List<SelectedRecord> selectByStatus(long entityId, String status) {
        List<SelectedRecord> result = new ArrayList<>();
        Long cursor = null;
        while (true) {
            var page = records.findRecords(entityId, PAGE_SIZE, cursor, status, Map.of());
            for (var row : page) {
                result.add(new SelectedRecord(row.id(), row.goldenKey(), row.status(), row.version(),
                        row.entityVersionId(), row.validFrom(), row.value()));
            }
            if (page.size() < PAGE_SIZE) {
                return result;
            }
            cursor = page.get(page.size() - 1).id();
            if (result.size() > maxRows) {
                return result;
            }
        }
    }

    private List<SelectedRecord> selectByKeys(long entityId, String status, List<String> keys) {
        List<SelectedRecord> result = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String key : keys) {
            var record = records.findByGoldenKey(entityId, key).orElse(null);
            if (record == null) {
                missing.add(key);
                continue;
            }
            if (status != null && !status.equals(record.status())) {
                continue;
            }
            var current = records.findCurrentVersion(record).orElse(null);
            result.add(new SelectedRecord(record.id(), record.goldenKey(), record.status(),
                    current == null ? null : current.version(),
                    current == null ? null : current.entityVersionId(),
                    current == null ? null : current.validFrom(),
                    current == null ? null : current.value()));
        }
        if (!missing.isEmpty()) {
            String listed = String.join(", ", missing.subList(0, Math.min(20, missing.size())));
            throw ApiException.notFound("записи не найдены: " + listed
                    + (missing.size() > 20 ? " и ещё " + (missing.size() - 20) : ""));
        }
        return result;
    }

    private List<ExportRow> currentRows(List<SelectedRecord> selected) {
        Map<Long, List<AttributeRow>> schemas = schemas(selected);
        Map<Long, Integer> versions = versionNumbers(selected);
        List<ExportRow> rows = new ArrayList<>();
        for (var record : selected) {
            if (record.version() == null || record.entityVersionId() == null) {
                continue;
            }
            rows.add(new ExportRow(record.goldenKey(), record.status(), record.version(),
                    versions.get(record.entityVersionId()), record.validFrom(), null,
                    null, null, null, masked(record.value(), record.goldenKey(),
                            record.entityVersionId(), schemas), schemas.getOrDefault(
                            record.entityVersionId(), List.of())));
        }
        return rows;
    }

    private List<ExportRow> versionRows(EntityRow entity, List<SelectedRecord> selected) {
        record VersionData(SelectedRecord record, RecordRepository.ExportVersionRow version) {}
        List<VersionData> data = new ArrayList<>();
        for (var record : selected) {
            for (var version : records.findVersionHistoryForExport(entity.id(), record.id())) {
                data.add(new VersionData(record, version));
            }
        }
        List<Long> versionIds = data.stream().map(item -> item.version().entityVersionId()).toList();
        Map<Long, List<AttributeRow>> schemas = metamodel.attributesOfVersions(versionIds);
        Map<Long, Integer> numbers = metamodel.versionNumbers(versionIds);

        List<ExportRow> rows = new ArrayList<>();
        for (var item : data) {
            var version = item.version();
            rows.add(new ExportRow(item.record().goldenKey(), item.record().status(),
                    version.version(), numbers.get(version.entityVersionId()),
                    version.validFrom(), version.validTo(), version.author(),
                    version.changeReason(), version.createdAt(),
                    masked(version.value(), item.record().goldenKey(),
                            version.entityVersionId(), schemas),
                    schemas.getOrDefault(version.entityVersionId(), List.of())));
        }
        return rows;
    }

    private Map<Long, List<AttributeRow>> schemas(Collection<SelectedRecord> selected) {
        return metamodel.attributesOfVersions(selected.stream()
                .map(SelectedRecord::entityVersionId).filter(java.util.Objects::nonNull).toList());
    }

    private Map<Long, Integer> versionNumbers(Collection<SelectedRecord> selected) {
        return metamodel.versionNumbers(selected.stream()
                .map(SelectedRecord::entityVersionId).filter(java.util.Objects::nonNull).toList());
    }

    private JsonNode masked(String value, String goldenKey, long entityVersionId,
                            Map<Long, List<AttributeRow>> schemas) {
        try {
            return masker.mask(mapper.readTree(value),
                    schemas.getOrDefault(entityVersionId, List.of()));
        } catch (Exception e) {
            throw new ApiException("битый jsonb у записи " + goldenKey);
        }
    }

    private byte[] toCsv(List<ExportRow> rows, boolean versions) {
        LinkedHashSet<String> attributeCodes = new LinkedHashSet<>();
        for (var row : rows) {
            if (row.schema() != null) {
                row.schema().forEach(attribute -> attributeCodes.add(attribute.code()));
            }
        }
        for (var row : rows) {
            if (row.attributes() != null && row.attributes().isObject()) {
                row.attributes().fieldNames().forEachRemaining(attributeCodes::add);
            }
        }

        List<String> header = new ArrayList<>(versions
                ? List.of("golden_key", "record_status", "record_version", "entity_version",
                          "valid_from", "valid_to", "author", "change_reason", "created_at")
                : List.of("golden_key", "record_status", "record_version", "entity_version", "valid_from"));
        header.addAll(attributeCodes);

        StringBuilder csv = new StringBuilder("\uFEFF");
        appendRow(csv, header);
        for (var row : rows) {
            List<String> values = new ArrayList<>(versions
                    ? List.of(row.goldenKey(), row.status(), String.valueOf(row.version()),
                               text(row.entityVersion()), text(row.validFrom()), text(row.validTo()),
                               text(row.author()), text(row.changeReason()), text(row.createdAt()))
                    : List.of(row.goldenKey(), row.status(), String.valueOf(row.version()),
                               text(row.entityVersion()), text(row.validFrom())));
            for (String code : attributeCodes) {
                JsonNode value = row.attributes() == null ? null : row.attributes().get(code);
                values.add(cell(value));
            }
            appendRow(csv, values);
        }
        return csv.toString().getBytes(StandardCharsets.UTF_8);
    }

    private void appendRow(StringBuilder csv, List<String> values) {
        for (int i = 0; i < values.size(); i++) {
            if (i > 0) {
                csv.append(',');
            }
            csv.append(escape(values.get(i)));
        }
        csv.append('\n');
    }

    private String escape(String value) {
        String text = value == null ? "" : value;
        if (text.contains(",") || text.contains("\"") || text.contains("\n") || text.contains("\r")) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }

    private String cell(JsonNode value) {
        if (value == null || value.isNull()) {
            return "";
        }
        if (value.isTextual()) {
            return value.asText();
        }
        if (value.isNumber() || value.isBoolean()) {
            return value.asText();
        }
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new ApiException("не удалось сериализовать значение атрибута");
        }
    }

    private String text(Object value) {
        return value == null ? "" : value.toString();
    }

    private String normalizeMode(String mode) {
        if (mode == null || mode.isBlank() || "current".equals(mode)) {
            return "current";
        }
        if ("versions".equals(mode)) {
            return "versions";
        }
        throw new ApiException("неизвестный режим экспорта: " + mode);
    }

    private String normalizeStatus(String status) {        if (status == null || status.isBlank() || "all".equals(status)) {
            return null;
        }
        if (!STATUSES.contains(status)) {
            throw new ApiException("неизвестный статус записи: " + status);
        }
        return status;
    }

    private List<String> normalizeKeys(List<String> keys) {
        if (keys == null) {
            return List.of();
        }
        LinkedHashSet<String> result = new LinkedHashSet<>();
        keys.stream()
                .filter(java.util.Objects::nonNull)
                .flatMap(key -> Arrays.stream(key.split(",")))
                .map(String::trim)
                .filter(key -> !key.isEmpty())
                .forEach(result::add);
        if (result.size() > 1000) {
            throw new ApiException("слишком много golden key в запросе (лимит 1000)");
        }
        return List.copyOf(result);
    }
}
