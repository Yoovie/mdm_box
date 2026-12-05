package io.mdmbox.metamodel.service;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.generation.GenerationService;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;
import io.mdmbox.metamodel.store.MetamodelRepository.EntityRow;
import io.mdmbox.metamodel.store.MetamodelRepository.SharedTypeRow;
import io.mdmbox.metamodel.store.MetamodelRepository.VersionRow;

/**
 * Операции над метамоделью (ADR-016): создание сущностей, наполнение
 * draft-версий атрибутами, публикация (вместе с генерацией физики, ADR-003).
 */
@Service
public class MetamodelService {

    private static final Pattern ENTITY_CODE = Pattern.compile("^[a-z][a-z0-9_]{0,49}$");
    private static final Pattern KEY_PREFIX = Pattern.compile("^[A-Z]{1,6}$");
    private static final Set<String> DATA_TYPES = Set.of(
            "string", "integer", "decimal", "boolean", "date", "timestamp",
            "enum", "ref", "composed");

    private final MetamodelRepository repo;
    private final GenerationService generation;
    private final ObjectMapper mapper;

    public MetamodelService(MetamodelRepository repo, GenerationService generation, ObjectMapper mapper) {
        this.repo = repo;
        this.generation = generation;
        this.mapper = mapper;
    }

    @Transactional
    public long createEntity(String code, String name, String kind, String keyPrefix) {
        if (!ENTITY_CODE.matcher(code).matches()) {
            throw new ApiException("code сущности должен быть ^[a-z][a-z0-9_]{0,49}$: " + code);
        }
        if (!KEY_PREFIX.matcher(keyPrefix).matches()) {
            throw new ApiException("key_prefix — 1-6 латинских заглавных букв: " + keyPrefix);
        }
        repo.findEntityByCode(code).ifPresent(e -> {
            throw ApiException.conflict("сущность уже существует: " + code);
        });
        repo.findEntityByKeyPrefix(keyPrefix).ifPresent(e -> {
            throw ApiException.conflict("префикс '" + keyPrefix + "' уже используется сущностью " + e.code());
        });
        repo.findEntityByName(name).ifPresent(e -> {
            throw ApiException.conflict("название уже используется сущностью " + e.code());
        });
        try {
            long entityId = repo.insertEntity(code, name, kind == null ? "flat" : kind, keyPrefix);
            repo.createDraftVersion(entityId); // первая draft-версия — сразу
            return entityId;
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("код, префикс или название сущности уже используются");
        }
    }

    /** Создать следующую draft-версию (после публикации предыдущей). */
    @Transactional
    public int createDraft(String entityCode) {
        EntityRow entity = entityOrThrow(entityCode);
        repo.findDraft(entity.id()).ifPresent(d -> {
            throw ApiException.conflict("черновик уже существует: версия " + d.version());
        });
        long versionId = repo.createDraftVersion(entity.id());
        return repo.findDraft(entity.id()).orElseThrow().version();
    }

    @Transactional
    public void addAttribute(String entityCode, AttributeSpec spec) {
        EntityRow entity = entityOrThrow(entityCode);
        VersionRow draft = repo.findDraft(entity.id())
                .orElseThrow(() -> ApiException.conflict(
                        "нет черновика; создайте версию: POST /api/metamodel/entities/" + entityCode + "/draft"));
        validateSpec(spec);
        if (repo.attributesOf(draft.id()).stream().anyMatch(attr -> attr.code().equals(spec.code()))) {
            throw ApiException.conflict("атрибут уже существует в draft: " + spec.code());
        }
        try {
            repo.insertAttribute(draft.id(), spec.code(), spec.name(), spec.dataType(),
                    spec.required(), spec.matchKey(), spec.uniquePerEntity(), spec.personalData(),
                    spec.multiple(), spec.refTargets(), spec.enumOptions(), spec.composedType(),
                    spec.validation());
        } catch (DataIntegrityViolationException e) {
            throw ApiException.conflict("атрибут уже существует в draft: " + spec.code());
        }
    }

    /**
     * Публикация: draft -> published, прежний published -> superseded,
     * генерация физики. Всё в одной транзакции (ADR-003/016).
     */
    @Transactional
    public int publish(String entityCode) {
        EntityRow entity = entityOrThrow(entityCode);
        VersionRow draft = repo.findDraft(entity.id())
                .orElseThrow(() -> ApiException.conflict("нет черновика для публикации"));
        List<AttributeRow> attributes = repo.attributesOf(draft.id());
        if (attributes.isEmpty()) {
            throw new ApiException("нельзя публиковать версию без атрибутов");
        }
        validateRefTargetsForPublish(attributes);

        repo.findPublished(entity.id()).ifPresent(p -> repo.markSuperseded(p.id()));
        repo.markPublished(draft.id());

        generation.generate(entity.id(), draft.id(), entity.code(), attributes);
        return draft.version();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> describe(String entityCode) {
        EntityRow entity = entityOrThrow(entityCode);
        var published = repo.findPublished(entity.id());
        var draft = repo.findDraft(entity.id());
        Map<String, Object> description = new HashMap<>();
        description.put("entity", entity);
        description.put("published", published.map(v -> Map.of(
                "version", v.version(),
                "attributes", repo.attributesOf(v.id()))).orElse(null));
        description.put("draft", draft.map(v -> Map.of(
                "version", v.version(),
                "attributes", repo.attributesOf(v.id()))).orElse(null));
        return description;
    }

    @Transactional(readOnly = true)
    public List<EntityRow> list() {
        return repo.listEntities();
    }

    @Transactional(readOnly = true)
    public List<SharedTypeRow> sharedTypes() {
        return repo.listSharedTypes();
    }

    @Transactional(readOnly = true)
    public List<EntityVersionHistory> versions(String entityCode) {
        EntityRow entity = entityOrThrow(entityCode);
        return repo.listVersions(entity.id()).stream()
                .map(version -> new EntityVersionHistory(version.version(), version.status(),
                        version.publishedAt(), repo.attributesOf(version.id())))
                .toList();
    }

    private void validateRefTargetsForPublish(List<AttributeRow> attributes) {
        for (AttributeRow attribute : attributes) {
            if (!"ref".equals(attribute.dataType())) {
                continue;
            }
            List<String> targets;
            try {
                targets = jsonStrings(attribute.refTargets(), "ref_targets");
            } catch (ApiException e) {
                throw ApiException.unprocessable("атрибут " + attribute.code() + ": " + e.getMessage());
            }
            if (targets.isEmpty()) {
                throw ApiException.unprocessable("атрибут " + attribute.code()
                        + ": для ref нужен непустой ref_targets (список кодов сущностей)");
            }
            for (String target : targets) {
                if (repo.findEntityByCode(target).isEmpty()) {
                    throw ApiException.unprocessable("атрибут " + attribute.code()
                            + ": ref_targets ссылается на несуществующую сущность: " + target);
                }
            }
        }
    }

    private void validateSpec(AttributeSpec spec) {
        if (!ENTITY_CODE.matcher(spec.code()).matches()) {
            throw new ApiException("code атрибута должен быть ^[a-z][a-z0-9_]{0,49}$: " + spec.code());
        }
        if (!DATA_TYPES.contains(spec.dataType())) {
            throw new ApiException("неизвестный data_type: " + spec.dataType()
                    + "; допустимые: " + DATA_TYPES);
        }
        if ("enum".equals(spec.dataType())) {
            List<String> options = jsonStrings(spec.enumOptions(), "enum_options");
            if (options.isEmpty() || options.stream().anyMatch(String::isBlank)) {
                throw new ApiException("для enum нужен непустой enum_options без пустых значений");
            }
        }
        if ("ref".equals(spec.dataType())) {
            List<String> targets = jsonStrings(spec.refTargets(), "ref_targets");
            if (targets.isEmpty()) {
                throw new ApiException("для ref нужен непустой ref_targets (список кодов сущностей)");
            }
            if (new HashSet<>(targets).size() != targets.size()) {
                throw new ApiException("ref_targets не должен содержать дубликаты");
            }
            for (String target : targets) {
                if (repo.findEntityByCode(target).isEmpty()) {
                    throw new ApiException("ref_targets ссылается на несуществующую сущность: " + target);
                }
            }
        }
        if ("composed".equals(spec.dataType())) {
            if (spec.composedType() == null || spec.composedType().isBlank()) {
                throw new ApiException("для composed нужен composed_type (код shared_type)");
            }
            if (!repo.sharedTypeExists(spec.composedType())) {
                throw new ApiException("composed_type ссылается на несуществующий shared_type: "
                        + spec.composedType());
            }
        }
    }

    private List<String> jsonStrings(String json, String field) {
        if (json == null) {
            throw new ApiException("для атрибута нужен " + field);
        }
        try {
            return mapper.readValue(json, new TypeReference<>() {});
        } catch (Exception e) {
            throw new ApiException(field + " должен быть JSON-массивом строк");
        }
    }

    private EntityRow entityOrThrow(String code) {
        return repo.findEntityByCode(code)
                .orElseThrow(() -> ApiException.notFound("сущность " + code));
    }

    public record EntityVersionHistory(int version, String status, OffsetDateTime publishedAt,
                                       List<AttributeRow> attributes) {}

    /** Входная спецификация атрибута (jsonb-поля — сырым json-текстом). */
    public record AttributeSpec(String code, String name, String dataType,
                                boolean required, boolean matchKey, boolean uniquePerEntity,
                                boolean personalData, boolean multiple, String refTargets,
                                String enumOptions, String composedType, String validation) {}
}
