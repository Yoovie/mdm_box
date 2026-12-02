package io.mdmbox.metamodel.generation;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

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
 * поэтому интерполяция в DDL безопасна.
 */
@Service
public class GenerationService {

    private final JdbcTemplate jdbc;

    public GenerationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void generate(long entityId, String code, List<AttributeRow> attributes) {
        createPartitions(entityId, code);
        createGoldenKeySequence(entityId);
        createAttributeIndexes(entityId, code, attributes);
        createCurrentView(code);
    }

    private void createPartitions(long entityId, String code) {
        jdbc.execute("CREATE TABLE IF NOT EXISTS record_%s PARTITION OF record FOR VALUES IN (%d)"
                .formatted(code, entityId));
        jdbc.execute("CREATE TABLE IF NOT EXISTS record_version_%s PARTITION OF record_version FOR VALUES IN (%d)"
                .formatted(code, entityId));
        jdbc.execute("CREATE TABLE IF NOT EXISTS record_version_archive_%s PARTITION OF record_version_archive FOR VALUES IN (%d)"
                .formatted(code, entityId));
    }

    private void createGoldenKeySequence(long entityId) {
        jdbc.execute("CREATE SEQUENCE IF NOT EXISTS golden_seq_%d".formatted(entityId));
    }

    private void createAttributeIndexes(long entityId, String code, List<AttributeRow> attributes) {
        String versionTable = "record_version_" + code;
        for (AttributeRow attr : attributes) {
            // Индексы имеет смысл строить по скалярным типам
            if (!isScalar(attr.dataType())) {
                continue;
            }
            String expr = "(value->>'%s')".formatted(attr.code());
            // Только «текущие» версии: история не участвует ни в уникальности,
            // ни в матчинге.
            String onlyCurrent = " WHERE valid_to = 'infinity'";
            if (attr.uniquePerEntity()) {
                jdbc.execute("CREATE UNIQUE INDEX IF NOT EXISTS uq_%s_%s ON %s (%s)%s"
                        .formatted(code, attr.code(), versionTable, expr, onlyCurrent));
            } else if (attr.matchKey()) {
                jdbc.execute("CREATE INDEX IF NOT EXISTS idx_%s_%s ON %s (%s)%s"
                        .formatted(code, attr.code(), versionTable, expr, onlyCurrent));
            }
        }
    }

    private void createCurrentView(String code) {
        jdbc.execute("""
                CREATE OR REPLACE VIEW v_%s AS
                SELECT r.golden_key,
                       r.status      AS record_status,
                       rv.version,
                       rv.value,
                       rv.valid_from,
                       rv.valid_to
                FROM record_%s r
                JOIN record_version_%s rv
                  ON rv.record_id = r.id
                 AND rv.entity_id = r.entity_id
                 AND rv.id = r.current_version_id
                """.formatted(code, code, code));
    }

    private boolean isScalar(String dataType) {
        return switch (dataType) {
            case "string", "integer", "decimal", "boolean", "date", "timestamp", "enum" -> true;
            default -> false; // ref, composed — jsonb-структуры, индексируем отдельно при необходимости
        };
    }
}
