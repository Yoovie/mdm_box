package io.mdmbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.dq.store.DataQualityRepository;
import io.mdmbox.metamodel.generation.GenerationService;
import io.mdmbox.metamodel.service.ContentPackService;
import io.mdmbox.metamodel.service.MetamodelService;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.records.service.StewardTaskService;
import io.mdmbox.records.store.RecordRepository;
import io.mdmbox.records.store.StewardTaskRepository;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

class ContentPackTest {

    @Test
    void canonicalContentPackIsLoadedWithoutFormatChanges() throws Exception {
        try (EmbeddedPostgres pg = EmbeddedPostgres.start()) {
            DataSource dataSource = pg.getPostgresDatabase();
            Flyway.configure().dataSource(dataSource).locations("classpath:db/migration").load().migrate();
            JdbcTemplate jdbc = new JdbcTemplate(dataSource);
            ObjectMapper mapper = new ObjectMapper();
            MetamodelRepository repository = new MetamodelRepository(jdbc);
            StewardTaskService stewardTasks = new StewardTaskService(mapper,
                    new StewardTaskRepository(jdbc), new DataQualityRepository(jdbc),
                    new RecordRepository(jdbc));
            MetamodelService metamodel = new MetamodelService(
                    repository, new GenerationService(jdbc), mapper, stewardTasks);
            ContentPackService contentPacks = new ContentPackService(metamodel, repository, mapper);
            TransactionTemplate transactions = new TransactionTemplate(
                    new DataSourceTransactionManager(dataSource));

            MockMultipartFile canonicalPack = canonicalPack();
            var report = transactions.execute(status -> contentPacks.importPack(canonicalPack));

            assertEquals("mdm-canonical-domains", report.pack());
            assertEquals("0.1", report.version());
            assertEquals(3, report.composed_types());
            assertEquals(6, report.entities());
            assertTrue(report.warnings().stream().anyMatch(warning -> warning.contains("checksum")));
            assertEquals(6, jdbc.queryForObject(
                    "SELECT COUNT(*) FROM entity_version WHERE status = 'published'", Integer.class));
            assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM composed_type", Integer.class));
            assertEquals(1, jdbc.queryForObject(
                    "SELECT COUNT(*) FROM attribute WHERE data_type = 'ref' "
                            + "AND ref_targets::text = '[\"legal_entity\", \"person\"]'",
                    Integer.class));
            assertEquals(0, jdbc.queryForObject(
                    "SELECT COUNT(*) FROM attribute WHERE data_type = 'composed' "
                            + "AND composed_type NOT IN (SELECT code FROM composed_type)",
                    Integer.class));
            assertEquals(2, jdbc.queryForObject(
                    "SELECT COUNT(*) FROM attribute WHERE code = 'phones' "
                            + "AND data_type = 'composed' AND composed_type = 'phone_typed' AND multiple",
                    Integer.class));
            assertEquals(1, jdbc.queryForObject(
                    "SELECT COUNT(*) FROM composed_type WHERE code = 'phone_typed' "
                            + "AND fields::text LIKE '%work%' AND fields::text LIKE '%mobile%'",
                    Integer.class));
        }
    }

    private MockMultipartFile canonicalPack() throws Exception {
        Path directory = Path.of("..", "MDM. Контент-пак").toAbsolutePath().normalize();
        Map<String, Path> files = new LinkedHashMap<>();
        try (var paths = Files.list(directory)) {
            paths.filter(path -> path.getFileName().toString().endsWith(".yaml"))
                    .sorted()
                    .forEach(path -> files.put(path.getFileName().toString(), path));
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (var file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(Files.readString(file.getValue()).getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return new MockMultipartFile("file", "canonical.zip", "application/zip", bytes.toByteArray());
    }
}
