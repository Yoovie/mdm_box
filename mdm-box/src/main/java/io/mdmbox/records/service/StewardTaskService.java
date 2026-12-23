package io.mdmbox.records.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.NullNode;

import io.mdmbox.common.ApiException;
import io.mdmbox.dq.store.DataQualityRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;
import io.mdmbox.records.store.RecordRepository;
import io.mdmbox.records.store.StewardTaskRepository;
import io.mdmbox.records.store.StewardTaskRepository.TaskRow;

/**
 * Задачи data steward (ADR-037): список, решения и автоматическая постановка
 * проверки DQ-правил при публикации новой версии метамодели.
 */
@Service
public class StewardTaskService {

    public record TaskView(UUID id, String taskType, String entityCode, String attributeCode,
                           String ruleCode, JsonNode details, String status, String author,
                           String resolution, String reason,
                           java.time.OffsetDateTime createdAt,
                           java.time.OffsetDateTime resolvedAt) {}

    private static final Set<String> STATUSES = Set.of("open", "resolved", "rejected");
    private static final Set<String> TASK_TYPES = Set.of(
            "dq_rule_review", "record_activation_failed");

    private final ObjectMapper mapper;
    private final StewardTaskRepository tasks;
    private final DataQualityRepository dqRules;
    private final RecordRepository records;

    public StewardTaskService(ObjectMapper mapper, StewardTaskRepository tasks,
                              DataQualityRepository dqRules, RecordRepository records) {
        this.mapper = mapper;
        this.tasks = tasks;
        this.dqRules = dqRules;
        this.records = records;
    }

    public List<TaskView> list(String status, String taskType, int limit) {
        if (status != null && !status.isBlank() && !STATUSES.contains(status)) {
            throw new ApiException("неизвестный статус задачи: " + status);
        }
        if (taskType != null && !taskType.isBlank() && !TASK_TYPES.contains(taskType)) {
            throw new ApiException("неизвестный тип задачи: " + taskType);
        }
        String effectiveStatus = status == null || status.isBlank() ? "open" : status;
        return tasks.list(effectiveStatus, taskType, limit).stream().map(this::toView).toList();
    }

    @Transactional
    public TaskView resolve(UUID id, String author, String reason) {
        return close(id, author, reason, "resolved", "resolved");
    }

    @Transactional
    public TaskView reject(UUID id, String author, String reason) {
        return close(id, author, reason, "rejected", "rejected");
    }

    private TaskView close(UUID id, String author, String reason, String status,
                           String resolution) {
        if (author == null || author.isBlank() || reason == null || reason.isBlank()) {
            throw new ApiException("author и reason обязательны");
        }
        TaskRow existing = tasks.find(id)
                .orElseThrow(() -> ApiException.notFound("задача " + id));
        if (!"open".equals(existing.status())) {
            throw ApiException.conflict("задача уже обработана: " + id);
        }
        if (!tasks.resolve(id, status, author.trim(), resolution, reason.trim())) {
            throw ApiException.conflict("задача уже обработана: " + id);
        }
        if ("resolved".equals(status) && "record_activation_failed".equals(existing.taskType())) {
            records.resolveActivationFailure(id);
        }
        return toView(tasks.find(id).orElseThrow());
    }

    /** Создаёт задачу стюарду по ошибке активации planned-версии записи. */
    @Transactional
    public UUID createActivationFailedTask(String entityCode, String goldenKey,
                                           int recordVersion, String errorMessage) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("golden_key", goldenKey);
        details.put("record_version", recordVersion);
        details.put("error_message", errorMessage);
        try {
            return tasks.insertActivationFailedTask(entityCode,
                    mapper.writeValueAsString(details));
        } catch (Exception e) {
            throw new ApiException("не удалось создать задачу стюарду: " + e.getMessage());
        }
    }

    /**
     * Сравнивает published-версии метамодели и создаёт задачи стюарду на активные
     * DQ-правила, чьи атрибуты удалены, деактивированы или изменили формат.
     */
    @Transactional
    public int createDqRuleReviewTasks(String entityCode, Integer previousVersion,
                                       int newVersion, List<AttributeRow> oldAttributes,
                                       List<AttributeRow> newAttributes) {
        if (previousVersion == null) {
            return 0;
        }
        Map<String, AttributeRow> oldByCode = new LinkedHashMap<>();
        for (AttributeRow attribute : oldAttributes) {
            oldByCode.put(attribute.code(), attribute);
        }
        Map<String, AttributeRow> newByCode = new LinkedHashMap<>();
        for (AttributeRow attribute : newAttributes) {
            newByCode.put(attribute.code(), attribute);
        }
        Map<String, Map<String, Object>> changes = new LinkedHashMap<>();
        for (AttributeRow oldAttribute : oldByCode.values()) {
            String code = oldAttribute.code();
            AttributeRow newAttribute = newByCode.get(code);
            if (newAttribute == null) {
                Map<String, Object> change = new LinkedHashMap<>();
                change.put("change", "removed");
                change.put("fields", List.of());
                changes.put(code, change);
                continue;
            }
            List<String> fields = new ArrayList<>();
            Map<String, Object> previous = new LinkedHashMap<>();
            Map<String, Object> current = new LinkedHashMap<>();
            compareField(fields, previous, current, "data_type",
                    oldAttribute.dataType(), newAttribute.dataType());
            compareField(fields, previous, current, "multiple",
                    oldAttribute.multiple(), newAttribute.multiple());
            compareField(fields, previous, current, "enum_type",
                    oldAttribute.enumType(), newAttribute.enumType());
            compareField(fields, previous, current, "enum_options",
                    oldAttribute.enumOptions(), newAttribute.enumOptions());
            compareField(fields, previous, current, "composed_type",
                    oldAttribute.composedType(), newAttribute.composedType());
            compareField(fields, previous, current, "ref_targets",
                    oldAttribute.refTargets(), newAttribute.refTargets());
            compareField(fields, previous, current, "validation",
                    oldAttribute.validation(), newAttribute.validation());
            if (!oldAttribute.deprecated() && newAttribute.deprecated()) {
                fields.add("deprecated");
                previous.put("deprecated", false);
                current.put("deprecated", true);
            }
            if (!fields.isEmpty()) {
                Map<String, Object> change = new LinkedHashMap<>();
                change.put("change", "format_changed");
                change.put("fields", fields);
                change.put("previous", previous);
                change.put("current", current);
                changes.put(code, change);
            }
        }
        if (changes.isEmpty()) {
            return 0;
        }
        int created = 0;
        for (var rule : dqRules.findRules(entityCode, "active")) {
            if (rule.attributeCode() == null) {
                continue;
            }
            Map<String, Object> change = changes.get(rule.attributeCode());
            if (change == null) {
                continue;
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("rule_name", rule.name());
            details.put("rule_type", rule.ruleType());
            details.put("previous_version", previousVersion);
            details.put("new_version", newVersion);
            details.put("attribute_code", rule.attributeCode());
            details.put("change", change);
            try {
                tasks.insertDqRuleReview(entityCode, rule.attributeCode(), rule.code(),
                        mapper.writeValueAsString(details));
            } catch (Exception e) {
                throw new ApiException("не удалось создать задачу стюарду: " + e.getMessage());
            }
            created++;
        }
        return created;
    }

    private void compareField(List<String> fields, Map<String, Object> previous,
                              Map<String, Object> current, String name,
                              Object oldValue, Object newValue) {
        if (!Objects.equals(oldValue, newValue)) {
            fields.add(name);
            previous.put(name, oldValue);
            current.put(name, newValue);
        }
    }

    private TaskView toView(TaskRow row) {
        return new TaskView(row.id(), row.taskType(), row.entityCode(), row.attributeCode(),
                row.ruleCode(), json(row.details()), row.status(), row.author(), row.resolution(),
                row.reason(), row.createdAt(), row.resolvedAt());
    }

    private JsonNode json(String value) {
        if (value == null || value.isBlank()) {
            return NullNode.getInstance();
        }
        try {
            return mapper.readTree(value);
        } catch (Exception e) {
            return NullNode.getInstance();
        }
    }
}
