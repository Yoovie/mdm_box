package io.mdmbox.metamodel.generation;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;

/**
 * Генерация физических объектов из метамодели (ADR-003).
 *
 * Выполняется при публикации версии сущности, в той же транзакции:
 *  - партиции record_<code> / record_version_<code> / record_version_archive_<code>;
 *  - последовательность golden key (ADR-019);
 *  - expression-индексы по match_key и unique-индексы по unique_per_entity
 *    (только по «текущим» версиям: valid_to = 'infinity');
 *  - view v_<code> = запись + её текущая версия.
 *
 * Код сущности валидируется при создании (^[a-z][a-z0-9_]{0,49}$),
 * поэтому интерполяция в DDL безопасна. Имена длиннее лимита PostgreSQL
 * сокращаются детерминированно; все объекты учитываются в generated_object.
 */
@Service
public class GenerationService {

    private static final int MAX_IDENTIFIER_BYTES = 63;
    private static final int HASH_LENGTH = 12;
    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("[a-z][a-z0-9_]{0,62}");

    private final JdbcTemplate jdbc;

    public GenerationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void generate(long entityId, long entityVersionId, String code, List<AttributeRow> attributes) {
        String recordTable = createPartition(entityId, entityVersionId, code,
                "record", "record_");
        String versionTable = createPartition(entityId, entityVersionId, code,
                "record_version", "record_version_");
        createPartition(entityId, entityVersionId, code,
                "record_version_archive", "record_version_archive_");
        createGoldenKeySequence(entityId, entityVersionId);
        createAttributeIndexes(entityId, entityVersionId, code, versionTable, attributes);
        createCurrentView(entityId, entityVersionId, code, recordTable, versionTable);
    }

    private String createPartition(long entityId, long entityVersionId, String code,
                                   String parentTable, String prefix) {
        String table = findExistingPartition(parentTable, entityId).orElse(null);
        if (table == null) {
            table = objectName(prefix + code);
            jdbc.execute("CREATE TABLE %s PARTITION OF %s FOR VALUES IN (%d)"
                    .formatted(table, parentTable, entityId));
        }
        register(entityId, entityVersionId, "table", table);
        return table;
    }

    private Optional<String> findExistingPartition(String parentTable, long entityId) {
        List<String> tables = jdbc.queryForList(
                """
                SELECT child.relname
                FROM pg_inherits inheritance
                JOIN pg_class child ON child.oid = inheritance.inhrelid
                JOIN pg_class parent ON parent.oid = inheritance.inhparent
                JOIN pg_namespace child_ns ON child_ns.oid = child.relnamespace
                JOIN pg_namespace parent_ns ON parent_ns.oid = parent.relnamespace
                WHERE parent.relname = ?
                  AND child_ns.nspname = current_schema()
                  AND parent_ns.nspname = current_schema()
                  AND pg_get_expr(child.relpartbound, child.oid) = ?
                """,
                String.class, parentTable, "FOR VALUES IN ('%d')".formatted(entityId));
        return tables.stream().findFirst();
    }

    private void createGoldenKeySequence(long entityId, long entityVersionId) {
        String sequence = objectName("golden_seq_" + entityId);
        jdbc.execute("CREATE SEQUENCE IF NOT EXISTS " + sequence);
        register(entityId, entityVersionId, "sequence", sequence);
    }

    private void createAttributeIndexes(long entityId, long entityVersionId, String code,
                                        String versionTable, List<AttributeRow> attributes) {
        adoptExistingIndexes(entityId, entityVersionId, versionTable);
        Set<String> currentIndexes = new HashSet<>();
        for (AttributeRow attr : attributes) {
            if (!isScalar(attr.dataType()) || attr.multiple()) {
                continue;
            }
            String prefix;
            boolean unique;
            if (attr.uniquePerEntity()) {
                prefix = "uq_";
                unique = true;
            } else if (attr.matchKey()) {
                prefix = "idx_";
                unique = false;
            } else {
                continue;
            }
            String index = objectName(prefix + entityId + "_" + attr.code());
            currentIndexes.add(index);
            String existingTable = indexTable(index);
            if (existingTable != null) {
                if (!existingTable.equals(versionTable)) {
                    throw ApiException.conflict("имя индекса " + index
                            + " уже занято таблицей " + existingTable);
                }
                register(entityId, entityVersionId, "index", index);
                continue;
            }
            String expr = "(value->>'%s')".formatted(attr.code());
            jdbc.execute("CREATE %sINDEX IF NOT EXISTS %s ON %s (%s) WHERE status = 'current' AND workflow_status = 'approved' AND record_active"
                    .formatted(unique ? "UNIQUE " : "", index, versionTable, expr));
            register(entityId, entityVersionId, "index", index);
        }
        removeObsoleteIndexes(entityId, versionTable, currentIndexes);
    }

    private String indexTable(String indexName) {
        List<String> tables = jdbc.queryForList(
                """
                SELECT tablename FROM pg_indexes
                WHERE schemaname = current_schema() AND indexname = ?
                """,
                String.class, indexName);
        return tables.isEmpty() ? null : tables.get(0);
    }

    private void adoptExistingIndexes(long entityId, long entityVersionId, String versionTable) {
        List<String> indexes = jdbc.queryForList(
                """
                SELECT indexname FROM pg_indexes
                WHERE schemaname = current_schema() AND tablename = ?
                """,
                String.class, versionTable);
        for (String index : indexes) {
            if ((index.startsWith("uq_") || index.startsWith("idx_"))
                    && SAFE_IDENTIFIER.matcher(index).matches()) {
                register(entityId, entityVersionId, "index", index);
            }
        }
    }

    private void removeObsoleteIndexes(long entityId, String versionTable, Set<String> currentIndexes) {
        List<String> registeredIndexes = jdbc.queryForList(
                "SELECT object_name FROM generated_object WHERE entity_id = ? AND object_type = 'index'",
                String.class, entityId);
        for (String index : registeredIndexes) {
            if (!currentIndexes.contains(index)) {
                if (versionTable.equals(indexTable(index))) {
                    jdbc.execute("DROP INDEX IF EXISTS " + index);
                }
                jdbc.update(
                        "DELETE FROM generated_object WHERE entity_id = ? AND object_name = ?",
                        entityId, index);
            }
        }
    }

    private void createCurrentView(long entityId, long entityVersionId, String code,
                                   String recordTable, String versionTable) {
        String view = objectName("v_" + code);
        jdbc.execute("""
                CREATE OR REPLACE VIEW %s AS
                SELECT r.golden_key,
                       r.status      AS record_status,
                       rv.version,
                       rv.value,
                       rv.valid_from,
                       rv.valid_to
                FROM %s r
                JOIN %s rv
                  ON rv.record_id = r.id
                 AND rv.entity_id = r.entity_id
                 AND rv.id = r.current_version_id
                """.formatted(view, recordTable, versionTable));
        register(entityId, entityVersionId, "view", view);
    }

    private void register(long entityId, long entityVersionId, String objectType, String objectName) {
        jdbc.update(
                """
                INSERT INTO generated_object (entity_id, entity_version_id, object_type, object_name)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (entity_id, object_name)
                DO UPDATE SET entity_version_id = EXCLUDED.entity_version_id,
                              object_type = EXCLUDED.object_type
                """,
                entityId, entityVersionId, objectType, objectName);
    }

    private String objectName(String fullName) {
        if (fullName.getBytes(StandardCharsets.UTF_8).length <= MAX_IDENTIFIER_BYTES) {
            return fullName;
        }
        String hash = sha256(fullName).substring(0, HASH_LENGTH);
        int prefixLength = MAX_IDENTIFIER_BYTES - HASH_LENGTH - 1;
        return fullName.substring(0, prefixLength) + "_" + hash;
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 недоступен", e);
        }
    }

    private boolean isScalar(String dataType) {
        return switch (dataType) {
            case "string", "integer", "decimal", "boolean", "date", "timestamp", "enum", "ref" -> true;
            default -> false;
        };
    }
}
