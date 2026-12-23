package io.mdmbox.dq.service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.dq.store.DataQualityRepository;
import io.mdmbox.dq.store.DataQualityRepository.FindingInput;
import io.mdmbox.dq.store.DataQualityRepository.FindingRow;
import io.mdmbox.dq.store.DataQualityRepository.RuleRow;
import io.mdmbox.dq.store.DataQualityRepository.RunRow;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;
import io.mdmbox.metamodel.store.MetamodelRepository.EntityRow;
import io.mdmbox.records.store.RecordRepository;
import io.mdmbox.records.store.RecordRepository.DqRecordRow;

/**
 * DQ-правила и запуск проверок (модуль dq, ADR-012).
 *
 * Правила хранятся в БД и привязаны к сущности и атрибуту published-версии.
 * Проверка читает текущие версии записей, не меняет данные и пишет findings
 * в историю запусков. Значения атрибутов в findings не попадают.
 */
@Service
public class DataQualityService {

    public record RuleRequest(String code, String name, String entityCode, String attributeCode,
                              String ruleType, String severity, Map<String, Object> params,
                              String description, String status) {}

    public record RunRequest(String entityCode, Boolean includeArchived) {}

    public record RuleView(String code, String name, String entityCode, String attributeCode,
                           String ruleType, String severity, Map<String, Object> params,
                           String description, String status,
                           OffsetDateTime createdAt, OffsetDateTime updatedAt) {}

    public record FindingView(String ruleCode, String ruleName, String severity, String entityCode,
                              String goldenKey, String attributeCode, String message) {}

    public record RunSummary(UUID id, String entityCode, String status, OffsetDateTime startedAt,
                             OffsetDateTime finishedAt, int recordsChecked, int rulesChecked,
                             int findings, int errors, String errorMessage) {}

    public record FindingPage(List<FindingView> items, Long next_cursor) {}

    private static final Set<String> RULE_TYPES = Set.of(
            "required", "regex", "length", "range", "unique", "ref_exists", "freshness");
    private static final Set<String> SEVERITIES = Set.of("error", "warning");
    private static final Set<String> STATUSES = Set.of("active", "archived");
    private static final Pattern CODE = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{1,62}$");
    private static final int PAGE_SIZE = 500;

    private static final Logger log = LoggerFactory.getLogger(DataQualityService.class);
    private static final String INTERRUPTED_RUN_MESSAGE =
            "запуск прерван перезапуском сервиса";

    private final ObjectMapper mapper;
    private final DataQualityRepository repository;
    private final MetamodelRepository metamodel;
    private final RecordRepository records;
    private final TransactionTemplate transactions;
    private final int maxRecords;
    private final int maxFindings;

    public DataQualityService(ObjectMapper mapper, DataQualityRepository repository,
                              MetamodelRepository metamodel, RecordRepository records,
                              PlatformTransactionManager transactionManager,
                              @Value("${mdm.dq.max-records:20000}") int maxRecords,
                              @Value("${mdm.dq.max-findings:10000}") int maxFindings) {
        this.mapper = mapper;
        this.repository = repository;
        this.metamodel = metamodel;
        this.records = records;
        this.transactions = new TransactionTemplate(transactionManager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.maxRecords = Math.max(1, maxRecords);
        this.maxFindings = Math.max(1, maxFindings);
    }

    /** При старте сервиса незавершённые running-запуски не могут продолжиться. */
    @EventListener(ApplicationReadyEvent.class)
    public void failInterruptedRunsOnStartup() {
        int failed = repository.failRunningRuns(INTERRUPTED_RUN_MESSAGE);
        if (failed > 0) {
            log.warn("Помечено {} прерванных DQ-запусков как failed", failed);
        }
    }

    // ------------------------------------------------------------------
    // Правила
    // ------------------------------------------------------------------

    public List<RuleView> listRules(String entityCode, String status) {
        return repository.findRules(entityCode, status).stream().map(this::toView).toList();
    }

    @Transactional
    public RuleView createRule(RuleRequest request) {
        if (request == null) {
            throw new ApiException("правило не передано");
        }
        String code = text(request.code());
        if (!CODE.matcher(code).matches()) {
            throw new ApiException("код правила: латиница, цифры и _, начинается с буквы (2–63)");
        }
        if (repository.findRuleByCode(code).isPresent()) {
            throw ApiException.conflict("правило уже существует: " + code);
        }
        String entityCode = text(request.entityCode());
        EntityRow entity = metamodel.findEntityByCode(entityCode)
                .orElseThrow(() -> ApiException.notFound("сущность " + entityCode));
        String ruleType = ruleType(request.ruleType());
        String severity = severity(request.severity());
        String attributeCode = normalizeAttribute(entity, ruleType, request.attributeCode());
        String params = normalizeParams(ruleType, request.params());
        long id;
        try {
            id = repository.insertRule(code, name(request.name()), entity.code(), attributeCode,
                    ruleType, severity, params, text(request.description()));
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("правило уже существует: " + code);
        }
        return toView(repository.findRuleByCode(code).orElseThrow());
    }

    @Transactional
    public RuleView updateRule(String code, RuleRequest request) {
        RuleRow existing = repository.findRuleByCode(text(code))
                .orElseThrow(() -> ApiException.notFound("правило " + code));
        if (request == null) {
            throw new ApiException("правило не передано");
        }
        String ruleType = ruleType(request.ruleType());
        String severity = severity(request.severity());
        EntityRow entity = metamodel.findEntityByCode(existing.entityCode())
                .orElseThrow(() -> ApiException.notFound("сущность " + existing.entityCode()));
        String attributeCode = normalizeAttribute(entity, ruleType, request.attributeCode());
        String params = normalizeParams(ruleType, request.params());
        String status = status(request.status());
        repository.updateRule(existing.id(), name(request.name()), attributeCode, ruleType,
                severity, params, text(request.description()), status);
        return toView(repository.findRuleByCode(existing.code()).orElseThrow());
    }

    @Transactional
    public void archiveRule(String code) {
        RuleRow existing = repository.findRuleByCode(text(code))
                .orElseThrow(() -> ApiException.notFound("правило " + code));
        repository.archiveRule(existing.id());
    }

    // ------------------------------------------------------------------
    // Запуск
    // ------------------------------------------------------------------

    public RunSummary run(RunRequest request) {
        String entityCode = request == null ? null : text(request.entityCode());
        boolean includeArchived = request != null && Boolean.TRUE.equals(request.includeArchived());
        Map<String, List<RuleRow>> rulesByEntity;
        String runEntityCode;
        if (entityCode == null || entityCode.isBlank()) {
            List<RuleRow> rules = repository.findRules(null, "active");
            if (rules.isEmpty()) {
                throw ApiException.conflict("нет активных правил");
            }
            rulesByEntity = rules.stream()
                    .collect(Collectors.groupingBy(RuleRow::entityCode, LinkedHashMap::new,
                            Collectors.toList()));
            runEntityCode = null;
        } else {
            EntityRow entity = metamodel.findEntityByCode(entityCode)
                    .orElseThrow(() -> ApiException.notFound("сущность " + entityCode));
            List<RuleRow> rules = repository.findRules(entity.code(), "active");
            if (rules.isEmpty()) {
                throw ApiException.conflict("у сущности нет активных правил: " + entity.code());
            }
            rulesByEntity = Map.of(entity.code(), rules);
            runEntityCode = entity.code();
        }
        final String finalEntityCode = runEntityCode;
        final Map<String, List<RuleRow>> finalRules = rulesByEntity;
        UUID runId = transactions.execute(status -> repository.insertRun(finalEntityCode));
        try {
            return transactions.execute(status ->
                    executeRun(runId, finalEntityCode, finalRules, includeArchived));
        } catch (RuntimeException e) {
            String message = e.getMessage() == null || e.getMessage().isBlank()
                    ? e.getClass().getSimpleName() : e.getMessage();
            if (message.length() > 4000) {
                message = message.substring(0, 4000);
            }
            final String errorMessage = message;
            transactions.executeWithoutResult(status -> repository.finishRun(
                    runId, "failed", 0, 0, 0, 0, errorMessage));
            throw e;
        }
    }

    private RunSummary executeRun(UUID runId, String entityCode,
                                  Map<String, List<RuleRow>> rulesByEntity,
                                  boolean includeArchived) {
        int recordsChecked = 0;
        int rulesChecked = 0;
        List<FindingInput> findings = new ArrayList<>();
        RefCache refCache = new RefCache();

        for (var entry : rulesByEntity.entrySet()) {
            EntityRow entity = metamodel.findEntityByCode(entry.getKey())
                    .orElseThrow(() -> ApiException.notFound("сущность " + entry.getKey()));
            List<RuleRow> rules = entry.getValue();
            rulesChecked += rules.size();
            EntityData data = load(entity, includeArchived);
            evaluate(entity, rules, data, findings, refCache);
            recordsChecked += data.records().size();
        }

        int errors = (int) findings.stream().filter(f -> "error".equals(f.severity())).count();
        repository.insertFindings(runId, findings);
        repository.finishRun(runId, "completed", recordsChecked, rulesChecked,
                findings.size(), errors, null);
        RunRow run = repository.findRun(runId).orElseThrow();
        return summary(run);
    }

    private record EntityData(List<DqRecordRow> records,
                              Map<Long, List<AttributeRow>> schemas) {}

    private EntityData load(EntityRow entity, boolean includeArchived) {
        List<DqRecordRow> rows = new ArrayList<>();
        Long cursor = null;
        while (true) {
            var page = records.findRecordsForDq(entity.id(), PAGE_SIZE, cursor, includeArchived);
            rows.addAll(page);
            if (rows.size() > maxRecords) {
                throw ApiException.unprocessable("слишком много записей для проверки: "
                        + rows.size() + " (лимит " + maxRecords + ")");
            }
            if (page.size() < PAGE_SIZE) {
                break;
            }
            cursor = page.get(page.size() - 1).id();
        }
        Map<Long, List<AttributeRow>> schemas = metamodel.attributesOfVersions(
                rows.stream().map(DqRecordRow::entityVersionId).toList());
        return new EntityData(rows, schemas);
    }

    private record RuleRuntime(RuleRow rule, Pattern pattern, Integer minLength, Integer maxLength,
                               BigDecimal minNumber, BigDecimal maxNumber, Integer maxDays) {}

    private RuleRuntime runtime(RuleRow rule) {
        Map<String, Object> params = params(rule);
        Pattern pattern = null;
        Integer minLength = null;
        Integer maxLength = null;
        Integer maxDays = null;
        BigDecimal minNumber = null;
        BigDecimal maxNumber = null;
        switch (rule.ruleType()) {
            case "regex" -> {
                Object value = params.get("pattern");
                if (value != null) {
                    pattern = Pattern.compile(value.toString());
                }
            }
            case "length" -> {
                minLength = intParam(params, "min");
                maxLength = intParam(params, "max");
            }
            case "range" -> {
                minNumber = decimalParam(params, "min");
                maxNumber = decimalParam(params, "max");
            }
            case "freshness" -> maxDays = intParam(params, "max_days");
            default -> {
            }
        }
        return new RuleRuntime(rule, pattern, minLength, maxLength, minNumber, maxNumber, maxDays);
    }

    private final class RefCache {
        private final Map<String, Optional<EntityRow>> entities = new HashMap<>();
        private final Map<String, Boolean> exists = new HashMap<>();

        EntityRow entity(String code) {
            return entities.computeIfAbsent(code, metamodel::findEntityByCode).orElse(null);
        }

        boolean exists(long entityId, String goldenKey) {
            return exists.computeIfAbsent(entityId + "\u0000" + goldenKey,
                    ignored -> records.findByGoldenKey(entityId, goldenKey).isPresent());
        }
    }

    private void evaluate(EntityRow entity, List<RuleRow> rules, EntityData data,
                          List<FindingInput> findings, RefCache refCache) {
        List<RuleRuntime> runtimes = rules.stream().map(this::runtime).toList();
        Map<String, Map<String, List<String>>> uniqueValues = new HashMap<>();
        for (RuleRuntime runtime : runtimes) {
            if ("unique".equals(runtime.rule().ruleType())) {
                uniqueValues.put(runtime.rule().code(), new LinkedHashMap<>());
            }
        }
        for (DqRecordRow record : data.records()) {
            JsonNode attributes;
            try {
                attributes = mapper.readTree(record.value());
            } catch (Exception e) {
                addSystemFinding(findings, entity.code(), record,
                        "не удалось разобрать атрибуты записи");
                continue;
            }
            List<AttributeRow> schema = data.schemas().getOrDefault(record.entityVersionId(), List.of());
            Map<String, AttributeRow> byCode = schema.stream()
                    .collect(Collectors.toMap(AttributeRow::code, a -> a, (a, b) -> a));
            for (RuleRuntime runtime : runtimes) {
                RuleRow rule = runtime.rule();
                if ("unique".equals(rule.ruleType()) && !"active".equals(record.status())) {
                    continue;
                }
                String attribute = rule.attributeCode();
                if ("freshness".equals(rule.ruleType())) {
                    evaluateFreshness(runtime, record, findings);
                    continue;
                }
                AttributeRow field = byCode.get(attribute);
                if (field == null) {
                    continue;
                }
                JsonNode node = attributes == null ? null : attributes.get(attribute);
                if (node == null || node.isNull()) {
                    if ("required".equals(rule.ruleType())) {
                        addFinding(findings, rule, record, "обязательный атрибут не заполнен");
                    }
                    continue;
                }
                List<JsonNode> values = new ArrayList<>();
                if (node.isArray()) {
                    node.forEach(values::add);
                    if (values.isEmpty() && "required".equals(rule.ruleType())) {
                        addFinding(findings, rule, record, "обязательный атрибут не заполнен");
                        continue;
                    }
                } else {
                    values.add(node);
                }
                for (JsonNode value : values) {
                    evaluateValue(runtime, field, value, record, findings, uniqueValues, refCache);
                }
            }
        }
        for (RuleRuntime runtime : runtimes) {
            RuleRow rule = runtime.rule();
            if (!"unique".equals(rule.ruleType())) {
                continue;
            }
            for (var group : uniqueValues.get(rule.code()).entrySet()) {
                if (group.getValue().size() > 1) {
                    addFinding(findings, rule, null, duplicateMessage(group.getValue()));
                }
            }
        }
    }

    private void evaluateValue(RuleRuntime runtime, AttributeRow field, JsonNode value,
                               DqRecordRow record, List<FindingInput> findings,
                               Map<String, Map<String, List<String>>> uniqueValues,
                               RefCache refCache) {
        RuleRow rule = runtime.rule();
        switch (rule.ruleType()) {
            case "required" -> {
                if (isBlank(value)) {
                    addFinding(findings, rule, record, "обязательный атрибут не заполнен");
                }
            }
            case "regex" -> {
                if (!value.isTextual()) {
                    addFinding(findings, rule, record, "значение не является строкой");
                } else if (runtime.pattern() == null
                        || !runtime.pattern().matcher(value.asText()).matches()) {
                    addFinding(findings, rule, record, "значение не соответствует шаблону");
                }
            }
            case "length" -> {
                if (!value.isTextual()) {
                    addFinding(findings, rule, record, "значение не является строкой");
                } else {
                    int length = value.asText().length();
                    if ((runtime.minLength() != null && length < runtime.minLength())
                            || (runtime.maxLength() != null && length > runtime.maxLength())) {
                        addFinding(findings, rule, record, "длина значения вне диапазона");
                    }
                }
            }
            case "range" -> {
                if (!value.isNumber()) {
                    addFinding(findings, rule, record, "значение не является числом");
                } else {
                    BigDecimal number = value.decimalValue();
                    if ((runtime.minNumber() != null
                            && number.compareTo(runtime.minNumber()) < 0)
                            || (runtime.maxNumber() != null
                            && number.compareTo(runtime.maxNumber()) > 0)) {
                        addFinding(findings, rule, record, "значение вне диапазона");
                    }
                }
            }
            case "unique" -> {
                if (!value.isValueNode()) {
                    addFinding(findings, rule, record, "значение не является скалярным");
                    return;
                }
                String key = value.isNumber()
                        ? value.decimalValue().stripTrailingZeros().toPlainString()
                        : value.asText();
                uniqueValues.get(rule.code()).computeIfAbsent(key, ignored -> new ArrayList<>())
                        .add(record.goldenKey());
            }
            case "ref_exists" -> {
                if (!value.isTextual()) {
                    addFinding(findings, rule, record, "значение не является строкой");
                    return;
                }
                String problem = refProblem(field.refTargets(), value.asText(), refCache);
                if (problem != null) {
                    addFinding(findings, rule, record, problem);
                }
            }
            default -> {
            }
        }
    }

    private void evaluateFreshness(RuleRuntime runtime, DqRecordRow record,
                                   List<FindingInput> findings) {
        Integer maxDays = runtime.maxDays();
        if (maxDays == null || record.updatedAt() == null) {
            return;
        }
        long days = ChronoUnit.DAYS.between(record.updatedAt().toInstant(), Instant.now());
        if (days > maxDays) {
            addFinding(findings, runtime.rule(), record,
                    "запись не обновлялась %d дн. (порог %d)".formatted(days, maxDays));
        }
    }

    private String refProblem(String refTargets, String goldenKey, RefCache refCache) {
        if (refTargets == null || refTargets.isBlank()) {
            return "у атрибута не заданы ref_targets";
        }
        try {
            JsonNode targets = mapper.readTree(refTargets);
            if (targets == null || !targets.isArray()) {
                return "битый ref_targets у атрибута";
            }
            for (JsonNode target : targets) {
                EntityRow entity = refCache.entity(target.asText());
                if (entity == null) {
                    continue;
                }
                String prefix = entity.keyPrefix() + "-";
                if (goldenKey.startsWith(prefix)) {
                    return refCache.exists(entity.id(), goldenKey)
                            ? null : "цель ссылки не найдена: " + goldenKey;
                }
            }
        } catch (Exception e) {
            return "битый ref_targets у атрибута";
        }
        return "ссылка не соответствует ref_targets";
    }

    private String duplicateMessage(List<String> keys) {
        Set<String> unique = new LinkedHashSet<>(keys);
        if (unique.size() == 1) {
            return "значение повторяется внутри записи " + unique.iterator().next();
        }
        String listed = unique.stream().limit(5).collect(Collectors.joining(", "));
        return "значение повторяется у записей: " + listed
                + (unique.size() > 5 ? " и ещё " + (unique.size() - 5) : "");
    }

    private void addFinding(List<FindingInput> findings, RuleRow rule, DqRecordRow record,
                            String message) {
        if (findings.size() >= maxFindings) {
            throw ApiException.unprocessable("слишком много нарушений: больше " + maxFindings
                    + "; сузьте набор правил или сущность");
        }
        findings.add(new FindingInput(rule.code(), rule.name(), rule.severity(),
                rule.entityCode(), record == null ? null : record.goldenKey(),
                rule.attributeCode(), message));
    }

    private void addSystemFinding(List<FindingInput> findings, String entityCode,
                                  DqRecordRow record, String message) {
        if (findings.size() >= maxFindings) {
            throw ApiException.unprocessable("слишком много нарушений: больше " + maxFindings
                    + "; сузьте набор правил или сущность");
        }
        findings.add(new FindingInput("SYSTEM", "Ошибка DQ-проверки", "error",
                entityCode, record.goldenKey(), null, message));
    }

    // ------------------------------------------------------------------
    // История
    // ------------------------------------------------------------------

    public List<RunSummary> history(String entityCode, int limit) {
        return repository.findRuns(entityCode, limit).stream().map(this::summary).toList();
    }

    public RunSummary getRun(UUID id) {
        RunRow run = repository.findRun(id)
                .orElseThrow(() -> ApiException.notFound("запуск проверки " + id));
        return summary(run);
    }

    public FindingPage findings(UUID runId, int limit, Long cursor) {
        repository.findRun(runId)
                .orElseThrow(() -> ApiException.notFound("запуск проверки " + runId));
        int effectiveLimit = Math.max(1, Math.min(limit, 500));
        List<FindingRow> rows = repository.findFindings(runId, cursor, effectiveLimit + 1);
        boolean hasMore = rows.size() > effectiveLimit;
        List<FindingRow> page = hasMore ? rows.subList(0, effectiveLimit) : rows;
        Long nextCursor = hasMore ? page.get(page.size() - 1).id() : null;
        return new FindingPage(page.stream().map(this::toView).toList(), nextCursor);
    }

    // ------------------------------------------------------------------
    // Валидация правила
    // ------------------------------------------------------------------

    private String normalizeAttribute(EntityRow entity, String ruleType, String attributeCode) {
        String attribute = text(attributeCode);
        if ("freshness".equals(ruleType)) {
            if (attribute != null) {
                throw new ApiException("правило freshness задаётся без атрибута");
            }
            return null;
        }
        if (attribute == null) {
            throw new ApiException("для правила " + ruleType + " нужен атрибут");
        }
        var published = metamodel.findPublished(entity.id())
                .orElseThrow(() -> ApiException.conflict(
                        "у сущности нет опубликованной версии: " + entity.code()));
        AttributeRow schema = metamodel.attributesOf(published.id()).stream()
                .filter(item -> item.code().equals(attribute)).findFirst()
                .orElseThrow(() -> ApiException.unprocessable(
                        "атрибут не найден в published-версии: " + attribute));
        boolean typeOk = switch (ruleType) {
            case "range" -> Set.of("integer", "decimal").contains(schema.dataType());
            case "ref_exists" -> "ref".equals(schema.dataType());
            case "regex", "length" -> Set.of("string", "date", "timestamp", "enum", "ref")
                    .contains(schema.dataType());
            case "unique" -> !"composed".equals(schema.dataType());
            default -> true;
        };
        if (!typeOk) {
            throw ApiException.unprocessable("правило " + ruleType
                    + " не применимо к атрибуту " + attribute + " типа " + schema.dataType());
        }
        return attribute;
    }

    private String normalizeParams(String ruleType, Map<String, Object> params) {
        Map<String, Object> source = params == null ? Map.of() : params;
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            switch (ruleType) {
                case "regex" -> {
                    String pattern = text(source.get("pattern"));
                    if (pattern == null) {
                        throw new ApiException("для regex нужен pattern");
                    }
                    try {
                        Pattern.compile(pattern);
                    } catch (PatternSyntaxException e) {
                        throw new ApiException("битый pattern: " + e.getDescription());
                    }
                    result.put("pattern", pattern);
                }
                case "length" -> {
                    Integer min = positiveOrZero(source.get("min"), "min");
                    Integer max = positiveOrZero(source.get("max"), "max");
                    if (min == null && max == null) {
                        throw new ApiException("для length нужен min или max");
                    }
                    if (min != null && max != null && min > max) {
                        throw new ApiException("min не может быть больше max");
                    }
                    if (min != null) {
                        result.put("min", min);
                    }
                    if (max != null) {
                        result.put("max", max);
                    }
                }
                case "range" -> {
                    BigDecimal min = decimal(source.get("min"), "min");
                    BigDecimal max = decimal(source.get("max"), "max");
                    if (min == null && max == null) {
                        throw new ApiException("для range нужен min или max");
                    }
                    if (min != null && max != null && min.compareTo(max) > 0) {
                        throw new ApiException("min не может быть больше max");
                    }
                    if (min != null) {
                        result.put("min", min);
                    }
                    if (max != null) {
                        result.put("max", max);
                    }
                }
                case "freshness" -> {
                    Integer days = positiveOrZero(source.get("max_days"), "max_days");
                    if (days == null || days < 1) {
                        throw new ApiException("для freshness нужен max_days > 0");
                    }
                    result.put("max_days", days);
                }
                default -> {
                }
            }
            return mapper.writeValueAsString(result);
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException("не удалось сохранить параметры правила: " + e.getMessage());
        }
    }

    private Integer positiveOrZero(Object value, String name) {
        if (value == null || value.toString().isBlank()) {
            return null;
        }
        try {
            int parsed = new BigDecimal(value.toString()).intValueExact();
            if (parsed < 0) {
                throw new ApiException(name + " не может быть отрицательным");
            }
            return parsed;
        } catch (ArithmeticException e) {
            throw new ApiException(name + " должен быть целым числом");
        } catch (NumberFormatException e) {
            throw new ApiException(name + " должен быть числом");
        }
    }

    private BigDecimal decimal(Object value, String name) {
        if (value == null || value.toString().isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(value.toString());
        } catch (NumberFormatException e) {
            throw new ApiException(name + " должен быть числом");
        }
    }

    private String ruleType(String value) {
        String type = text(value);
        if (type == null || !RULE_TYPES.contains(type)) {
            throw new ApiException("неизвестный тип правила: " + value);
        }
        return type;
    }

    private String severity(String value) {
        String severity = text(value) == null ? "error" : text(value);
        if (!SEVERITIES.contains(severity)) {
            throw new ApiException("важность должна быть error или warning");
        }
        return severity;
    }

    private String status(String value) {
        String status = text(value) == null ? "active" : text(value);
        if (!STATUSES.contains(status)) {
            throw new ApiException("статус правила должен быть active или archived");
        }
        return status;
    }

    private String name(String value) {
        String name = text(value);
        if (name == null) {
            throw new ApiException("название правила обязательно");
        }
        return name;
    }

    private String text(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }

    private Integer intParam(Map<String, Object> params, String key) {
        Object value = params.get(key);
        return value == null ? null : new BigDecimal(value.toString()).intValueExact();
    }

    private BigDecimal decimalParam(Map<String, Object> params, String key) {
        Object value = params.get(key);
        return value == null ? null : new BigDecimal(value.toString());
    }

    private Map<String, Object> params(RuleRow rule) {
        if (rule.params() == null || rule.params().isBlank()) {
            return Map.of();
        }
        try {
            return mapper.readValue(rule.params(), new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    private boolean isBlank(JsonNode value) {
        return value == null || value.isNull()
                || (value.isTextual() && value.asText().isBlank());
    }

    // ------------------------------------------------------------------
    // Представления
    // ------------------------------------------------------------------

    private RuleView toView(RuleRow rule) {
        return new RuleView(rule.code(), rule.name(), rule.entityCode(), rule.attributeCode(),
                rule.ruleType(), rule.severity(), params(rule), rule.description(), rule.status(),
                rule.createdAt(), rule.updatedAt());
    }

    private RunSummary summary(RunRow run) {
        return new RunSummary(run.id(), run.entityCode(), run.status(), run.startedAt(),
                run.finishedAt(), run.recordsChecked(), run.rulesChecked(), run.findings(),
                run.errors(), run.errorMessage());
    }

    private FindingView toView(FindingInput finding) {
        return new FindingView(finding.ruleCode(), finding.ruleName(), finding.severity(),
                finding.entityCode(), finding.goldenKey(), finding.attributeCode(),
                finding.message());
    }

    private FindingView toView(FindingRow finding) {
        return new FindingView(finding.ruleCode(), finding.ruleName(), finding.severity(),
                finding.entityCode(), finding.goldenKey(), finding.attributeCode(),
                finding.message());
    }
}
