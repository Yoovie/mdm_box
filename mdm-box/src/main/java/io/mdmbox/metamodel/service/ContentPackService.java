package io.mdmbox.metamodel.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.service.MetamodelService.AttributeSpec;
import io.mdmbox.metamodel.store.MetamodelRepository;

@Service
public class ContentPackService {

    private static final int MAX_ENTRY_SIZE = 10 * 1024 * 1024;
    private static final int MAX_PACK_SIZE = 50 * 1024 * 1024;
    private static final Set<String> ENTITY_FIELDS = Set.of(
            "code", "name", "kind", "key_prefix", "description", "match_keys", "attributes", "constraints");
    private static final Set<String> ATTRIBUTE_FIELDS = Set.of(
            "code", "name", "data_type", "required", "match_key", "unique_per_entity",
            "personal_data", "multiple", "ref_targets", "enum_options", "composed_type", "validation",
            "masking_policy", "masking_fields", "default");

    private final MetamodelService metamodel;
    private final MetamodelRepository repo;
    private final ObjectMapper mapper;

    public ContentPackService(MetamodelService metamodel, MetamodelRepository repo, ObjectMapper mapper) {
        this.metamodel = metamodel;
        this.repo = repo;
        this.mapper = mapper;
    }

    @Transactional
    public ContentPackReport importPack(MultipartFile file) {
        Map<String, byte[]> entries = readZip(file);
        String manifestPath = manifestPath(entries);
        String prefix = manifestPath.substring(0, manifestPath.length() - "manifest.yaml".length());
        Map<String, Object> manifest = map(readYaml(entries.get(manifestPath), manifestPath), manifestPath);
        List<String> contents = stringList(manifest.get("contents"), manifestPath + ".contents", false);
        if (contents.isEmpty()) {
            throw new ApiException("манифест контент-пака не содержит files в contents");
        }

        List<NormalizedComposedType> composedTypes = new ArrayList<>();
        List<NormalizedEntity> entities = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        for (String relativePath : contents) {
            checkRelativePath(relativePath);
            if (!visited.add(relativePath)) {
                throw new ApiException("файл повторяется в contents: " + relativePath);
            }
            byte[] yaml = entries.get(prefix + relativePath);
            if (yaml == null) {
                throw new ApiException("файл из contents отсутствует в архиве: " + relativePath);
            }
            Map<String, Object> document = map(readYaml(yaml, relativePath), relativePath);
            if (document.containsKey("composed_types")) {
                for (Object value : list(document.get("composed_types"), relativePath + ".composed_types")) {
                    composedTypes.add(normalizeComposedType(value, relativePath, warnings));
                }
            } else if (document.containsKey("entity")) {
                entities.add(normalizeEntity(document.get("entity"), relativePath, warnings));
            } else {
                throw new ApiException(relativePath + ": ожидается entity или composed_types");
            }
        }

        for (NormalizedComposedType composedType : composedTypes) {
            if (repo.composedTypeExists(composedType.code())) {
                throw ApiException.conflict("составной тип уже существует: " + composedType.code());
            }
            if (repo.dataTypeExists(composedType.code())) {
                throw ApiException.conflict("код типа уже занят: " + composedType.code());
            }
            repo.insertComposedType(composedType.code(), composedType.name(), toJson(composedType.fields()));
        }
        for (NormalizedEntity entity : entities) {
            metamodel.createEntity(entity.code(), entity.name(), entity.kind(), entity.keyPrefix());
        }
        for (NormalizedEntity entity : entities) {
            for (NormalizedAttribute attribute : entity.attributes()) {
                metamodel.addAttribute(entity.code(), toSpec(attribute));
            }
        }
        for (NormalizedEntity entity : entities) {
            metamodel.publish(entity.code());
        }

        return new ContentPackReport(
                scalar(manifest.get("pack"), "manifest.pack"),
                scalar(manifest.get("version"), "manifest.version"),
                composedTypes.size(), entities.size(), List.copyOf(warnings));
    }

    private NormalizedComposedType normalizeComposedType(Object value, String path, List<String> warnings) {
        Map<String, Object> source = map(value, path + ".composed_types[]");
        String code = string(source.get("code"), path + ".composed_type.code");
        String name = string(source.get("name"), path + ".composed_type.name");
        List<Map<String, Object>> fields = new ArrayList<>();
        for (Object field : list(source.get("fields"), path + ".composed_type.fields")) {
            NormalizedAttribute attribute = normalizeAttribute(field, path + "." + code, Set.of(), warnings);
            fields.add(attributeMap(attribute));
        }
        if (fields.isEmpty()) {
            throw new ApiException(path + "." + code + ": composed_type должен содержать fields");
        }
        return new NormalizedComposedType(code, name, fields);
    }

    private NormalizedEntity normalizeEntity(Object value, String path, List<String> warnings) {
        Map<String, Object> source = map(value, path + ".entity");
        rejectUnknownFields(source, ENTITY_FIELDS, path + ".entity");
        String code = string(source.get("code"), path + ".entity.code");
        Set<String> matchKeys = new HashSet<>(stringList(
                source.getOrDefault("match_keys", List.of()), path + "." + code + ".match_keys", false));
        List<NormalizedAttribute> attributes = new ArrayList<>();
        Set<String> attributeCodes = new HashSet<>();
        for (Object attribute : list(source.get("attributes"), path + "." + code + ".attributes")) {
            NormalizedAttribute normalized = normalizeAttribute(
                    attribute, path + "." + code, matchKeys, warnings);
            attributeCodes.add(normalized.code());
            attributes.add(normalized);
        }
        if (attributes.isEmpty()) {
            throw new ApiException(path + "." + code + ": сущность должна содержать атрибуты");
        }
        for (String matchKey : matchKeys) {
            if (!attributeCodes.contains(matchKey)) {
                throw new ApiException(path + "." + code + ": match_keys ссылается на неизвестный атрибут "
                        + matchKey);
            }
        }
        if (source.containsKey("description")) {
            warnings.add(code + ": description не хранится в текущей метамодели");
        }
        if (source.containsKey("constraints")) {
            warnings.add(code + ": constraints сохранены в исходном пакете, но не импортированы");
        }
        return new NormalizedEntity(code, string(source.get("name"), path + ".entity.name"),
                source.containsKey("kind") ? string(source.get("kind"), path + ".entity.kind") : "flat",
                string(source.get("key_prefix"), path + ".entity.key_prefix"), attributes);
    }

    private NormalizedAttribute normalizeAttribute(Object value, String path, Set<String> matchKeys,
                                                    List<String> warnings) {
        Map<String, Object> source = map(value, path + ".attribute");
        rejectUnknownFields(source, ATTRIBUTE_FIELDS, path + ".attribute");
        String code = string(source.get("code"), path + ".attribute.code");
        String dataType = string(source.get("data_type"), path + "." + code + ".data_type");
        List<String> refTargets = source.containsKey("ref_targets")
                ? stringList(source.get("ref_targets"), path + "." + code + ".ref_targets", false) : null;
        List<String> enumOptions = source.containsKey("enum_options")
                ? stringList(source.get("enum_options"), path + "." + code + ".enum_options", true) : null;
        String composedType = source.containsKey("composed_type")
                ? string(source.get("composed_type"), path + "." + code + ".composed_type") : null;
        Map<String, Object> validation = normalizeValidation(
                source.get("validation"), path + "." + code + ".validation", warnings);
        String maskingPolicy = source.containsKey("masking_policy")
                ? string(source.get("masking_policy"), path + "." + code + ".masking_policy") : "none";
        List<String> maskingFields = source.containsKey("masking_fields")
                ? stringList(source.get("masking_fields"), path + "." + code + ".masking_fields", true) : null;
        if (source.containsKey("default")) {
            warnings.add(code + ": default не поддержан текущей метамоделью и не импортирован");
        }
        boolean matchKey = source.containsKey("match_key")
                ? bool(source.get("match_key"), path + "." + code + ".match_key") : matchKeys.contains(code);
        return new NormalizedAttribute(code, string(source.get("name"), path + "." + code + ".name"), dataType,
                source.containsKey("required") && bool(source.get("required"), path + "." + code + ".required"),
                matchKey,
                source.containsKey("unique_per_entity")
                        && bool(source.get("unique_per_entity"), path + "." + code + ".unique_per_entity"),
                source.containsKey("personal_data")
                        && bool(source.get("personal_data"), path + "." + code + ".personal_data"),
                source.containsKey("multiple")
                        && bool(source.get("multiple"), path + "." + code + ".multiple"),
                refTargets, enumOptions, composedType, validation, maskingPolicy, maskingFields);
    }

    private Map<String, Object> normalizeValidation(Object value, String path, List<String> warnings) {
        if (value == null) {
            return null;
        }
        if (value instanceof Map<?, ?> source && !source.containsKey("type")) {
            Map<String, Object> validation = map(source, path);
            if (validation.containsKey("regex")) {
                string(validation.get("regex"), path + ".regex");
            }
            return validation;
        }
        List<Object> sourceRules = value instanceof List<?>
                ? list(value, path) : List.of(value);
        List<Map<String, Object>> rules = new ArrayList<>();
        String regex = null;
        for (Object item : sourceRules) {
            Map<String, Object> rule = map(item, path + "[]");
            String type = string(rule.get("type"), path + ".type");
            rules.add(rule);
            if ("regex".equals(type)) {
                if (regex != null) {
                    throw new ApiException(path + ": поддерживается только одно regex-правило");
                }
                regex = string(rule.get("pattern"), path + ".pattern");
            } else {
                warnings.add(path + ": правило " + type + " сохранено, но пока не исполняется");
            }
        }
        Map<String, Object> normalized = new LinkedHashMap<>();
        normalized.put("rules", rules);
        if (regex != null) {
            normalized.put("regex", regex);
        }
        return normalized;
    }

    private AttributeSpec toSpec(NormalizedAttribute attribute) {
        return new AttributeSpec(attribute.code(), attribute.name(), attribute.dataType(),
                attribute.required(), attribute.matchKey(), attribute.uniquePerEntity(), attribute.personalData(),
                attribute.multiple(), toJson(attribute.refTargets()), toJson(attribute.enumOptions()),
                null, attribute.composedType(),
                toJson(attribute.validation()), attribute.maskingPolicy(), toJson(attribute.maskingFields()));
    }

    private Map<String, Object> attributeMap(NormalizedAttribute attribute) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("code", attribute.code());
        result.put("name", attribute.name());
        result.put("data_type", attribute.dataType());
        result.put("required", attribute.required());
        result.put("personal_data", attribute.personalData());
        result.put("multiple", attribute.multiple());
        if (attribute.refTargets() != null) result.put("ref_targets", attribute.refTargets());
        if (attribute.enumOptions() != null) result.put("enum_options", attribute.enumOptions());
        if (attribute.composedType() != null) result.put("composed_type", attribute.composedType());
        if (attribute.validation() != null) result.put("validation", attribute.validation());
        if (attribute.maskingPolicy() != null && !"none".equals(attribute.maskingPolicy())) {
            result.put("masking_policy", attribute.maskingPolicy());
        }
        if (attribute.maskingFields() != null) result.put("masking_fields", attribute.maskingFields());
        return result;
    }

    private Map<String, byte[]> readZip(MultipartFile file) {
        Map<String, byte[]> entries = new HashMap<>();
        int totalSize = 0;
        try (ZipInputStream zip = new ZipInputStream(file.getInputStream())) {
            ZipEntry entry;
            byte[] buffer = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                checkRelativePath(name);
                if (entries.containsKey(name)) {
                    throw new ApiException("архив содержит повторяющийся файл: " + name);
                }
                ByteArrayOutputStream output = new ByteArrayOutputStream();
                int read;
                while ((read = zip.read(buffer)) >= 0) {
                    totalSize += read;
                    if (output.size() + read > MAX_ENTRY_SIZE || totalSize > MAX_PACK_SIZE) {
                        throw new ApiException("контент-пак превышает допустимый размер");
                    }
                    output.write(buffer, 0, read);
                }
                entries.put(name, output.toByteArray());
            }
        } catch (IOException e) {
            throw new ApiException("не удалось прочитать ZIP контент-пака: " + e.getMessage());
        }
        return entries;
    }

    private String manifestPath(Map<String, byte[]> entries) {
        if (entries.containsKey("manifest.yaml")) {
            return "manifest.yaml";
        }
        List<String> manifests = entries.keySet().stream()
                .filter(name -> name.endsWith("/manifest.yaml") && name.indexOf('/') == name.lastIndexOf('/'))
                .sorted().toList();
        if (manifests.size() != 1) {
            throw new ApiException("в архиве должен быть один manifest.yaml в корне или в одной общей папке");
        }
        return manifests.get(0);
    }

    private Object readYaml(byte[] content, String path) {
        try {
            LoaderOptions options = new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setMaxAliasesForCollections(20);
            options.setNestingDepthLimit(30);
            options.setCodePointLimit(MAX_ENTRY_SIZE);
            Object document = new Yaml(new SafeConstructor(options))
                    .load(new String(content, StandardCharsets.UTF_8));
            if (document == null) {
                throw new ApiException(path + ": пустой YAML-документ");
            }
            return document;
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            throw new ApiException(path + ": невалидный YAML: " + e.getMessage());
        }
    }

    private void checkRelativePath(String path) {
        if (path == null || path.isBlank() || path.startsWith("/") || path.contains("\\")) {
            throw new ApiException("некорректный путь в контент-паке: " + path);
        }
        for (String segment : path.split("/")) {
            if (segment.isBlank() || segment.equals(".") || segment.equals("..")) {
                throw new ApiException("некорректный путь в контент-паке: " + path);
            }
        }
    }

    private Map<String, Object> map(Object value, String path) {
        if (!(value instanceof Map<?, ?> source)) {
            throw new ApiException(path + ": ожидается объект");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (var entry : source.entrySet()) {
            if (!(entry.getKey() instanceof String key)) {
                throw new ApiException(path + ": ключи YAML должны быть строками");
            }
            result.put(key, entry.getValue());
        }
        return result;
    }

    private List<Object> list(Object value, String path) {
        if (!(value instanceof List<?> source)) {
            throw new ApiException(path + ": ожидается список");
        }
        return new ArrayList<>(source);
    }

    private List<String> stringList(Object value, String path, boolean allowScalars) {
        List<String> result = new ArrayList<>();
        for (Object item : list(value, path)) {
            if (item == null || item instanceof Map<?, ?> || item instanceof List<?>
                    || !allowScalars && !(item instanceof String)) {
                throw new ApiException(path + ": ожидается список строк");
            }
            String text = item.toString();
            if (text.isBlank() || result.contains(text)) {
                throw new ApiException(path + ": значения не должны быть пустыми или повторяться");
            }
            result.add(text);
        }
        return result;
    }

    private String string(Object value, String path) {
        if (!(value instanceof String text) || text.isBlank()) {
            throw new ApiException(path + ": ожидается непустая строка");
        }
        return text;
    }

    private String scalar(Object value, String path) {
        if (value == null || value instanceof Map<?, ?> || value instanceof List<?>
                || value.toString().isBlank()) {
            throw new ApiException(path + ": ожидается скалярное значение");
        }
        return value.toString();
    }

    private boolean bool(Object value, String path) {
        if (!(value instanceof Boolean bool)) {
            throw new ApiException(path + ": ожидается boolean");
        }
        return bool;
    }

    private void rejectUnknownFields(Map<String, Object> source, Set<String> allowed, String path) {
        for (String field : source.keySet()) {
            if (!allowed.contains(field)) {
                throw new ApiException(path + ": неизвестное поле " + field);
            }
        }
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new ApiException("не удалось нормализовать контент-пак: " + e.getMessage());
        }
    }

    public record ContentPackReport(String pack, String version, int composed_types,
                                    int entities, List<String> warnings) {}

    private record NormalizedComposedType(String code, String name, List<Map<String, Object>> fields) {}

    private record NormalizedEntity(String code, String name, String kind, String keyPrefix,
                                    List<NormalizedAttribute> attributes) {}

    private record NormalizedAttribute(String code, String name, String dataType, boolean required,
                                       boolean matchKey, boolean uniquePerEntity, boolean personalData,
                                       boolean multiple, List<String> refTargets, List<String> enumOptions,
                                       String composedType, Map<String, Object> validation,
                                       String maskingPolicy, List<String> maskingFields) {}
}
