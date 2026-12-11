package io.mdmbox.metamodel.store;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * Доступ к метамодели (ADR-016): фиксированные реляционные таблицы
 * entity / entity_version / attribute / shared_type.
 */
@Repository
public class MetamodelRepository {

    public record EntityRow(long id, String code, String name, String kind,
                            String keyPrefix, String status) {}

    public record VersionRow(long id, long entityId, int version, String status,
                             OffsetDateTime publishedAt) {}

    public record SharedTypeRow(String code, String name, String fields) {}

    public record EnumTypeRow(String code, String name, String options) {}

    public record AttributeRow(long id, String code, String name, String dataType,
                               boolean required, boolean matchKey, boolean uniquePerEntity,
                               boolean personalData, boolean multiple, String refTargets,
                               String enumOptions, String enumType, String composedType, String validation,
                               boolean deprecated) {}

    private static final RowMapper<EntityRow> ENTITY_MAPPER = (rs, n) -> new EntityRow(
            rs.getLong("id"), rs.getString("code"), rs.getString("name"),
            rs.getString("kind"), rs.getString("key_prefix"), rs.getString("status"));

    private static final RowMapper<VersionRow> VERSION_MAPPER = (rs, n) -> new VersionRow(
            rs.getLong("id"), rs.getLong("entity_id"), rs.getInt("version"), rs.getString("status"),
            rs.getObject("published_at", OffsetDateTime.class));

    private static final RowMapper<SharedTypeRow> SHARED_TYPE_MAPPER = (rs, n) -> new SharedTypeRow(
            rs.getString("code"), rs.getString("name"), rs.getString("fields"));

    private static final RowMapper<EnumTypeRow> ENUM_TYPE_MAPPER = (rs, n) -> new EnumTypeRow(
            rs.getString("code"), rs.getString("name"), rs.getString("options"));

    private static final RowMapper<AttributeRow> ATTRIBUTE_MAPPER = (rs, n) -> new AttributeRow(
            rs.getLong("id"), rs.getString("code"), rs.getString("name"),
            rs.getString("data_type"), rs.getBoolean("required"), rs.getBoolean("match_key"),
            rs.getBoolean("unique_per_entity"), rs.getBoolean("personal_data"), rs.getBoolean("multiple"),
            rs.getString("ref_targets"), rs.getString("enum_options"), rs.getString("enum_type"),
            rs.getString("composed_type"), rs.getString("validation"), rs.getBoolean("deprecated"));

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

    public void insertSharedType(String code, String name, String fields) {
        jdbc.update("INSERT INTO shared_type (code, name, fields) VALUES (?, ?, ?::jsonb)",
                code, name, fields);
    }

    public boolean sharedTypeExists(String code) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM shared_type WHERE code = ?)", Boolean.class, code));
    }

    public Optional<SharedTypeRow> findSharedType(String code) {
        List<SharedTypeRow> rows = jdbc.query(
                "SELECT * FROM shared_type WHERE code = ?", SHARED_TYPE_MAPPER, code);
        return rows.stream().findFirst();
    }

    public void updateSharedType(String code, String name, String fields) {
        jdbc.update("UPDATE shared_type SET name = ?, fields = ?::jsonb WHERE code = ?", name, fields, code);
    }

    public int deleteSharedType(String code) {
        return jdbc.update("DELETE FROM shared_type WHERE code = ?", code);
    }

    public int countAttributeUsagesBySharedType(String code) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM attribute WHERE composed_type = ?", Integer.class, code);
        return count == null ? 0 : count;
    }

    public List<SharedTypeRow> listSharedTypes() {
        return jdbc.query("SELECT * FROM shared_type ORDER BY code", SHARED_TYPE_MAPPER);
    }

    public void insertEnumType(String code, String name, String options) {
        jdbc.update("INSERT INTO enum_type (code, name, options) VALUES (?, ?, ?::jsonb)", code, name, options);
    }

    public boolean enumTypeExists(String code) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM enum_type WHERE code = ?)", Boolean.class, code));
    }

    public Optional<EnumTypeRow> findEnumType(String code) {
        List<EnumTypeRow> rows = jdbc.query("SELECT * FROM enum_type WHERE code = ?", ENUM_TYPE_MAPPER, code);
        return rows.stream().findFirst();
    }

    public void updateEnumType(String code, String name, String options) {
        jdbc.update("UPDATE enum_type SET name = ?, options = ?::jsonb WHERE code = ?", name, options, code);
    }

    public int deleteEnumType(String code) {
        return jdbc.update("DELETE FROM enum_type WHERE code = ?", code);
    }

    public int countAttributeUsagesByEnumType(String code) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM attribute WHERE enum_type = ?", Integer.class, code);
        return count == null ? 0 : count;
    }

    public List<EnumTypeRow> listEnumTypes() {
        return jdbc.query("SELECT * FROM enum_type ORDER BY code", ENUM_TYPE_MAPPER);
    }

    public int countSharedTypeFieldUsagesByEnumType(String code) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM shared_type WHERE EXISTS (SELECT 1 FROM jsonb_array_elements(fields) f WHERE f->>'enum_type' = ? OR f->>'data_type' = ?)",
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
                                String enumOptions, String enumType, String composedType, String validation) {
        Long id = jdbc.queryForObject(
                """
                INSERT INTO attribute (entity_version_id, code, name, data_type, required,
                                       match_key, unique_per_entity, personal_data, multiple,
                                       ref_targets, enum_options, enum_type, composed_type, validation)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, ?::jsonb)
                RETURNING id
                """,
                Long.class, entityVersionId, code, name, dataType, required,
                matchKey, uniquePerEntity, personalData, multiple, refTargets, enumOptions,
                enumType, composedType, validation);
        return id;
    }

    public int updateAttribute(long entityVersionId, String code, String name, String dataType,
                               boolean required, boolean matchKey, boolean uniquePerEntity,
                               boolean personalData, boolean multiple, String refTargets,
                               String enumOptions, String enumType, String composedType, String validation) {
        return jdbc.update(
                """
                UPDATE attribute SET name = ?, data_type = ?, required = ?, match_key = ?,
                                     unique_per_entity = ?, personal_data = ?, multiple = ?,
                                     ref_targets = ?::jsonb, enum_options = ?::jsonb,
                                     enum_type = ?, composed_type = ?, validation = ?::jsonb
                WHERE entity_version_id = ? AND code = ?
                """,
                name, dataType, required, matchKey, uniquePerEntity, personalData, multiple,
                refTargets, enumOptions, enumType, composedType, validation, entityVersionId, code);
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
}
