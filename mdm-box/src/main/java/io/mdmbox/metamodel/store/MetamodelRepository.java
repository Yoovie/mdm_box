package io.mdmbox.metamodel.store;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * Доступ к метамодели (ADR-016): фиксированные реляционные таблицы
 * entity / entity_version / attribute / composed_type.
 */
@Repository
public class MetamodelRepository {

    public record EntityRow(long id, String code, String name, String kind,
                            String keyPrefix, String status) {}

    public record VersionRow(long id, long entityId, int version, String status,
                             OffsetDateTime publishedAt) {}

    public record ComposedTypeRow(String code, String name, String fields, String status) {}

    public record EnumTypeRow(String code, String name, String options, String status) {}

    public record AttributeRow(long id, String code, String name, String dataType,
                               boolean required, boolean matchKey, boolean uniquePerEntity,
                               boolean personalData, boolean multiple, String refTargets,
                               String enumOptions, String enumType, String composedType, String validation,
                               String maskingPolicy, String maskingFields, boolean deprecated) {}

    private static final RowMapper<EntityRow> ENTITY_MAPPER = (rs, n) -> new EntityRow(
            rs.getLong("id"), rs.getString("code"), rs.getString("name"),
            rs.getString("kind"), rs.getString("key_prefix"), rs.getString("status"));

    private static final RowMapper<VersionRow> VERSION_MAPPER = (rs, n) -> new VersionRow(
            rs.getLong("id"), rs.getLong("entity_id"), rs.getInt("version"), rs.getString("status"),
            rs.getObject("published_at", OffsetDateTime.class));

    private static final RowMapper<ComposedTypeRow> COMPOSED_TYPE_MAPPER = (rs, n) -> new ComposedTypeRow(
            rs.getString("code"), rs.getString("name"), rs.getString("fields"), rs.getString("status"));

    private static final RowMapper<EnumTypeRow> ENUM_TYPE_MAPPER = (rs, n) -> new EnumTypeRow(
            rs.getString("code"), rs.getString("name"), rs.getString("options"), rs.getString("status"));

    private static final RowMapper<AttributeRow> ATTRIBUTE_MAPPER = (rs, n) -> new AttributeRow(
            rs.getLong("id"), rs.getString("code"), rs.getString("name"),
            rs.getString("data_type"), rs.getBoolean("required"), rs.getBoolean("match_key"),
            rs.getBoolean("unique_per_entity"), rs.getBoolean("personal_data"), rs.getBoolean("multiple"),
            rs.getString("ref_targets"), rs.getString("enum_options"), rs.getString("enum_type"),
            rs.getString("composed_type"), rs.getString("validation"),
            rs.getString("masking_policy"), rs.getString("masking_fields"), rs.getBoolean("deprecated"));

    private final JdbcTemplate jdbc;

    public MetamodelRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public long insertEntity(String code, String name, String kind, String keyPrefix) {
        Long id = jdbc.queryForObject(
                "INSERT INTO entity (code, name, kind, key_prefix) VALUES (?, ?, ?, ?) RETURNING id",
                Long.class, code, name, kind, keyPrefix);
        return id;
    }

    public Optional<EntityRow> findEntityByCode(String code) {
        List<EntityRow> rows = jdbc.query(
                "SELECT * FROM entity WHERE code = ?", ENTITY_MAPPER, code);
        return rows.stream().findFirst();
    }

    public Optional<EntityRow> findEntityByKeyPrefix(String keyPrefix) {
        List<EntityRow> rows = jdbc.query(
                "SELECT * FROM entity WHERE key_prefix = ?", ENTITY_MAPPER, keyPrefix);
        return rows.stream().findFirst();
    }

    public Optional<EntityRow> findEntityByName(String name) {
        List<EntityRow> rows = jdbc.query("SELECT * FROM entity WHERE name = ?", ENTITY_MAPPER, name);
        return rows.stream().findFirst();
    }

    public List<EntityRow> listEntities() {
        return jdbc.query("SELECT * FROM entity ORDER BY code", ENTITY_MAPPER);
    }

    public void insertComposedType(String code, String name, String fields) {
        jdbc.update("INSERT INTO composed_type (code, name, fields) VALUES (?, ?, ?::jsonb)",
                code, name, fields);
        jdbc.update("""
                INSERT INTO data_type (code, name, kind, status, fields)
                VALUES (?, ?, 'composed', 'active', ?::jsonb)
                """, code, name, fields);
    }

    public boolean dataTypeExists(String code) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM data_type WHERE code = ?)", Boolean.class, code));
    }

    public boolean composedTypeExists(String code) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM composed_type WHERE code = ?)", Boolean.class, code));
    }

    public Optional<ComposedTypeRow> findComposedType(String code) {
        List<ComposedTypeRow> rows = jdbc.query(
                """
                SELECT st.code, st.name, st.fields, COALESCE(dt.status, 'active') AS status
                FROM composed_type st
                LEFT JOIN data_type dt ON dt.code = st.code
                WHERE st.code = ?
                """, COMPOSED_TYPE_MAPPER, code);
        return rows.stream().findFirst();
    }

    public void updateComposedType(String code, String name, String fields) {
        jdbc.update("UPDATE composed_type SET name = ?, fields = ?::jsonb WHERE code = ?", name, fields, code);
        jdbc.update("""
                INSERT INTO data_type (code, name, kind, status, fields)
                VALUES (?, ?, 'composed', 'active', ?::jsonb)
                ON CONFLICT (code) DO UPDATE SET name = EXCLUDED.name, kind = 'composed', fields = EXCLUDED.fields, options = NULL
                """, code, name, fields);
    }

    public int archiveComposedType(String code) {
        int updated = jdbc.update("UPDATE data_type SET status = 'archived' WHERE code = ? AND kind = 'composed'", code);
        if (updated == 0) {
            jdbc.update("""
                    INSERT INTO data_type (code, name, kind, status, fields)
                    SELECT code, name, 'composed', 'archived', fields FROM composed_type WHERE code = ?
                    ON CONFLICT (code) DO UPDATE SET status = 'archived'
                    """, code);
        }
        return updated == 0 ? 1 : updated;
    }

    public int unarchiveComposedType(String code) {
        return jdbc.update("UPDATE data_type SET status = 'active' WHERE code = ? AND kind = 'composed'", code);
    }

    public int deleteComposedType(String code) {
        int deleted = jdbc.update("DELETE FROM composed_type WHERE code = ?", code);
        jdbc.update("DELETE FROM data_type WHERE code = ? AND kind = 'composed'", code);
        return deleted;
    }

    public int countAttributeUsagesByComposedType(String code) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM attribute WHERE composed_type = ? OR type_code = ?", Integer.class, code, code);
        return count == null ? 0 : count;
    }

    public int countComposedTypeFieldUsagesByComposedType(String code) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM composed_type WHERE code <> ? AND EXISTS (SELECT 1 FROM jsonb_array_elements(fields) f WHERE f->>'composed_type' = ? OR f->>'data_type' = ?)",
                Integer.class, code, code, code);
        return count == null ? 0 : count;
    }

    public List<ComposedTypeRow> listComposedTypes() {
        return jdbc.query("""
                SELECT st.code, st.name, st.fields, COALESCE(dt.status, 'active') AS status
                FROM composed_type st
                LEFT JOIN data_type dt ON dt.code = st.code
                ORDER BY st.code
                """, COMPOSED_TYPE_MAPPER);
    }

    public void insertEnumType(String code, String name, String options) {
        jdbc.update("INSERT INTO enum_type (code, name, options) VALUES (?, ?, ?::jsonb)", code, name, options);
        jdbc.update("""
                INSERT INTO data_type (code, name, kind, status, options)
                VALUES (?, ?, 'enum', 'active', ?::jsonb)
                """, code, name, options);
    }

    public boolean enumTypeExists(String code) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM enum_type WHERE code = ?)", Boolean.class, code));
    }

    public Optional<EnumTypeRow> findEnumType(String code) {
        List<EnumTypeRow> rows = jdbc.query("""
                SELECT e.code, e.name, e.options, COALESCE(dt.status, 'active') AS status
                FROM enum_type e
                LEFT JOIN data_type dt ON dt.code = e.code
                WHERE e.code = ?
                """, ENUM_TYPE_MAPPER, code);
        return rows.stream().findFirst();
    }

    public void updateEnumType(String code, String name, String options) {
        jdbc.update("UPDATE enum_type SET name = ?, options = ?::jsonb WHERE code = ?", name, options, code);
        jdbc.update("""
                INSERT INTO data_type (code, name, kind, status, options)
                VALUES (?, ?, 'enum', 'active', ?::jsonb)
                ON CONFLICT (code) DO UPDATE SET name = EXCLUDED.name, kind = 'enum', options = EXCLUDED.options, fields = NULL
                """, code, name, options);
    }

    public int archiveEnumType(String code) {
        int updated = jdbc.update("UPDATE data_type SET status = 'archived' WHERE code = ? AND kind = 'enum'", code);
        if (updated == 0) {
            jdbc.update("""
                    INSERT INTO data_type (code, name, kind, status, options)
                    SELECT code, name, 'enum', 'archived', options FROM enum_type WHERE code = ?
                    ON CONFLICT (code) DO UPDATE SET status = 'archived'
                    """, code);
        }
        return updated == 0 ? 1 : updated;
    }

    public int unarchiveEnumType(String code) {
        return jdbc.update("UPDATE data_type SET status = 'active' WHERE code = ? AND kind = 'enum'", code);
    }

    public int deleteEnumType(String code) {
        int deleted = jdbc.update("DELETE FROM enum_type WHERE code = ?", code);
        jdbc.update("DELETE FROM data_type WHERE code = ? AND kind = 'enum'", code);
        return deleted;
    }

    public int countAttributeUsagesByEnumType(String code) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM attribute WHERE enum_type = ? OR type_code = ?", Integer.class, code, code);
        return count == null ? 0 : count;
    }

    public List<EnumTypeRow> listEnumTypes() {
        return jdbc.query("""
                SELECT e.code, e.name, e.options, COALESCE(dt.status, 'active') AS status
                FROM enum_type e
                LEFT JOIN data_type dt ON dt.code = e.code
                ORDER BY e.code
                """, ENUM_TYPE_MAPPER);
    }

    public int countComposedTypeFieldUsagesByEnumType(String code) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM composed_type WHERE EXISTS (SELECT 1 FROM jsonb_array_elements(fields) f WHERE f->>'enum_type' = ? OR f->>'data_type' = ?)",
                Integer.class, code, code);
        return count == null ? 0 : count;
    }

    /** Новая draft-версия = max(version) + 1. */
    public long createDraftVersion(long entityId) {
        Long id = jdbc.queryForObject(
                """
                INSERT INTO entity_version (entity_id, version)
                SELECT ?, COALESCE(MAX(version), 0) + 1
                FROM entity_version WHERE entity_id = ?
                RETURNING id
                """,
                Long.class, entityId, entityId);
        return id;
    }

    public Optional<VersionRow> findDraft(long entityId) {
        List<VersionRow> rows = jdbc.query(
                "SELECT * FROM entity_version WHERE entity_id = ? AND status = 'draft'",
                VERSION_MAPPER, entityId);
        return rows.stream().findFirst();
    }

    public Optional<VersionRow> findPublished(long entityId) {
        List<VersionRow> rows = jdbc.query(
                "SELECT * FROM entity_version WHERE entity_id = ? AND status = 'published'",
                VERSION_MAPPER, entityId);
        return rows.stream().findFirst();
    }

    public Optional<VersionRow> findVersionById(long versionId) {
        List<VersionRow> rows = jdbc.query(
                "SELECT * FROM entity_version WHERE id = ?", VERSION_MAPPER, versionId);
        return rows.stream().findFirst();
    }

    /** Внутренний id версии метамодели по коду сущности и номеру версии (для маскирования ленты). */
    public Optional<Long> findVersionId(String entityCode, int version) {
        List<Long> ids = jdbc.query(
                """
                SELECT ev.id
                FROM entity_version ev
                JOIN entity e ON e.id = ev.entity_id
                WHERE e.code = ? AND ev.version = ?
                """,
                (rs, n) -> rs.getLong("id"), entityCode, version);
        return ids.stream().findFirst();
    }

    public void markPublished(long versionId) {
        jdbc.update(
                "UPDATE entity_version SET status = 'published', published_at = now() WHERE id = ?",
                versionId);
    }

    public void markSuperseded(long versionId) {
        jdbc.update("UPDATE entity_version SET status = 'superseded' WHERE id = ?", versionId);
    }

    public long insertAttribute(long entityVersionId, String code, String name, String dataType,
                                boolean required, boolean matchKey, boolean uniquePerEntity,
                                boolean personalData, boolean multiple, String refTargets,
                                String enumOptions, String enumType, String composedType, String validation,
                                String maskingPolicy, String maskingFields) {
        String typeCode = "enum".equals(dataType) ? enumType : "composed".equals(dataType) ? composedType : dataType;
        String policy = maskingPolicy == null || maskingPolicy.isBlank() ? "none" : maskingPolicy;
        String fields = "partial".equals(policy) ? maskingFields : null;
        Long id = jdbc.queryForObject(
                """
                INSERT INTO attribute (entity_version_id, code, name, data_type, required,
                                       match_key, unique_per_entity, personal_data, multiple,
                                       ref_targets, enum_options, enum_type, composed_type, validation,
                                       masking_policy, masking_fields, type_code)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?::jsonb, ?, ?::jsonb, ?)
                RETURNING id
                """,
                Long.class, entityVersionId, code, name, dataType, required,
                matchKey, uniquePerEntity, personalData, multiple, refTargets, enumOptions,
                enumType, composedType, validation, policy, fields, typeCode);
        return id;
    }

    public int updateAttribute(long entityVersionId, String code, String name, String dataType,
                               boolean required, boolean matchKey, boolean uniquePerEntity,
                               boolean personalData, boolean multiple, String refTargets,
                               String enumOptions, String enumType, String composedType, String validation,
                               String maskingPolicy, String maskingFields) {
        String typeCode = "enum".equals(dataType) ? enumType : "composed".equals(dataType) ? composedType : dataType;
        String policy = maskingPolicy == null || maskingPolicy.isBlank() ? "none" : maskingPolicy;
        String fields = "partial".equals(policy) ? maskingFields : null;
        return jdbc.update(
                """
                UPDATE attribute SET name = ?, data_type = ?, required = ?, match_key = ?,
                                     unique_per_entity = ?, personal_data = ?, multiple = ?,
                                     ref_targets = ?::jsonb, enum_options = ?::jsonb,
                                     enum_type = ?, composed_type = ?, validation = ?::jsonb,
                                     masking_policy = ?, masking_fields = ?::jsonb, type_code = ?
                WHERE entity_version_id = ? AND code = ?
                """,
                name, dataType, required, matchKey, uniquePerEntity, personalData, multiple,
                refTargets, enumOptions, enumType, composedType, validation, policy, fields,
                typeCode, entityVersionId, code);
    }

    public int deleteAttribute(long entityVersionId, String code) {
        return jdbc.update("DELETE FROM attribute WHERE entity_version_id = ? AND code = ?",
                entityVersionId, code);
    }

    public int deleteVersion(long versionId) {
        jdbc.update("DELETE FROM attribute WHERE entity_version_id = ?", versionId);
        return jdbc.update("DELETE FROM entity_version WHERE id = ? AND status = 'draft'", versionId);
    }

    public List<VersionRow> listVersions(long entityId) {
        return jdbc.query(
                "SELECT * FROM entity_version WHERE entity_id = ? ORDER BY version DESC",
                VERSION_MAPPER, entityId);
    }

    public List<AttributeRow> attributesOf(long entityVersionId) {
        return jdbc.query(
                "SELECT * FROM attribute WHERE entity_version_id = ? ORDER BY code",
                ATTRIBUTE_MAPPER, entityVersionId);
    }

    /** Атрибуты сразу для набора версий метамодели — чтобы не делать N+1 при чтении списка. */
    /** Номера версий метамодели по их id — для экспорта (entity_version в CSV). */
    public Map<Long, Integer> versionNumbers(Collection<Long> entityVersionIds) {
        if (entityVersionIds == null || entityVersionIds.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = entityVersionIds.stream().distinct().toList();
        String placeholders = String.join(", ", java.util.Collections.nCopies(ids.size(), "?"));
        Map<Long, Integer> result = new HashMap<>();
        jdbc.query("SELECT id, version FROM entity_version WHERE id IN (" + placeholders + ")",
                rs -> {
                    result.put(rs.getLong("id"), rs.getInt("version"));
                }, ids.toArray());
        return result;
    }

    public Map<Long, List<AttributeRow>> attributesOfVersions(Collection<Long> entityVersionIds) {        if (entityVersionIds == null || entityVersionIds.isEmpty()) {
            return Map.of();
        }
        List<Long> ids = entityVersionIds.stream().distinct().toList();
        String placeholders = String.join(", ", java.util.Collections.nCopies(ids.size(), "?"));
        record VersionAttribute(long entityVersionId, AttributeRow attribute) {}
        List<VersionAttribute> rows = jdbc.query(
                "SELECT * FROM attribute WHERE entity_version_id IN (" + placeholders + ") ORDER BY code",
                (rs, n) -> new VersionAttribute(rs.getLong("entity_version_id"), ATTRIBUTE_MAPPER.mapRow(rs, n)),
                ids.toArray());
        Map<Long, List<AttributeRow>> result = new HashMap<>();
        for (VersionAttribute row : rows) {
            result.computeIfAbsent(row.entityVersionId(), key -> new ArrayList<>()).add(row.attribute());
        }
        return result;
    }
}
