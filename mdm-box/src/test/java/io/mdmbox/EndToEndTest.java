package io.mdmbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;

import io.mdmbox.common.ApiException;
import io.mdmbox.integration.outbox.OutboxController;
import io.mdmbox.integration.outbox.OutboxService;
import io.mdmbox.metamodel.api.MetamodelController;
import io.mdmbox.metamodel.generation.GenerationService;
import io.mdmbox.metamodel.service.ContentPackService;
import io.mdmbox.metamodel.service.MetamodelService;
import io.mdmbox.metamodel.service.MetamodelService.AttributeSpec;
import io.mdmbox.metamodel.service.MetamodelService.AttributeView;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.records.api.RecordController;
import io.mdmbox.records.api.StewardController;
import io.mdmbox.records.service.AttributeMasker;
import io.mdmbox.records.service.CreateRequestService;
import io.mdmbox.dq.service.DataQualityService;
import io.mdmbox.dq.service.DataQualityService.RuleRequest;
import io.mdmbox.dq.service.DataQualityService.RunRequest;
import io.mdmbox.dq.store.DataQualityRepository;
import io.mdmbox.records.service.CsvImportService;
import io.mdmbox.records.service.CsvUpdateService;
import io.mdmbox.records.service.CsvDeactivationService;
import io.mdmbox.records.service.RecordExportService;
import io.mdmbox.records.service.DeactivationService;
import io.mdmbox.records.service.RecordActivationService;
import io.mdmbox.records.service.CreateRequestService.CreateRequest;
import io.mdmbox.records.service.ReadMaskGuard;
import io.mdmbox.records.service.RecordValidator;
import io.mdmbox.records.service.StewardService;
import io.mdmbox.records.service.StewardTaskService;
import io.mdmbox.records.service.UpdateRecordService;
import io.mdmbox.records.service.UpdateRecordService.UpdateRequest;
import io.mdmbox.records.store.PendingRequestRepository;
import io.mdmbox.records.store.RecordRepository;
import io.mdmbox.records.store.StewardTaskRepository;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

/**
 * Сквозной сценарий MVP на embedded PostgreSQL:
 * метамодель -> публикация (генерация физики) -> create-request ->
 * идемпотентность -> матчинг -> чтение -> обновление -> outbox.
 */
class EndToEndTest {

    private MetamodelService metamodelService;
    private ContentPackService contentPackService;
    private CreateRequestService createRequestService;
    private CsvImportService csvImportService;
    private CsvUpdateService csvUpdateService;
    private CsvDeactivationService csvDeactivationService;
    private RecordExportService recordExportService;
    private DataQualityService dataQualityService;
    private UpdateRecordService updateRecordService;
    private DeactivationService deactivationService;
    private RecordActivationService activationService;
    private StewardService stewardService;
    private StewardTaskService stewardTaskService;
    private StewardTaskRepository stewardTasks;
    private PendingRequestRepository pendingRequests;
    private RecordValidator validator;
    private OutboxController outboxController;
    private RecordController recordController;
    private StewardController stewardController;
    private RecordRepository records;
    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;
    private ObjectMapper mapper;
    private EmbeddedPostgres pg;

    @BeforeEach
    void setUp() {
        try {
            pg = EmbeddedPostgres.start();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        DataSource ds = pg.getPostgresDatabase();
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();

        jdbc = new JdbcTemplate(ds);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(ds));
        mapper = new ObjectMapper();
        MetamodelRepository metamodelRepo = new MetamodelRepository(jdbc);
        records = new RecordRepository(jdbc);
        OutboxService outbox = new OutboxService(jdbc, mapper);
        AttributeMasker masker = new AttributeMasker(mapper);
        outboxController = new OutboxController(jdbc, mapper, metamodelRepo, masker);
        DataQualityRepository dataQualityRepository = new DataQualityRepository(jdbc);
        stewardTasks = new StewardTaskRepository(jdbc);
        stewardTaskService = new StewardTaskService(mapper, stewardTasks, dataQualityRepository, records);
        metamodelService = new MetamodelService(metamodelRepo, new GenerationService(jdbc), mapper,
                stewardTaskService);
        contentPackService = new ContentPackService(metamodelService, metamodelRepo, mapper);
        validator = new RecordValidator(mapper, metamodelRepo, records);
        ReadMaskGuard readMaskGuard = new ReadMaskGuard(mapper);
        createRequestService = new CreateRequestService(
                jdbc, mapper, metamodelRepo, records, outbox, validator, readMaskGuard);
        csvImportService = new CsvImportService(mapper, createRequestService, metamodelRepo,
                transactions.getTransactionManager(), 2);
        updateRecordService = new UpdateRecordService(mapper, metamodelRepo, records, outbox, validator, readMaskGuard);
        csvUpdateService = new CsvUpdateService(mapper, jdbc, metamodelRepo, records,
                updateRecordService, transactions.getTransactionManager());
        deactivationService = new DeactivationService(mapper, metamodelRepo, records, outbox);
        pendingRequests = new PendingRequestRepository(jdbc);
        stewardService = new StewardService(mapper, metamodelRepo, records, outbox, validator,
                readMaskGuard, createRequestService, pendingRequests);
        stewardController = new StewardController(stewardService, metamodelRepo, masker, mapper);
        csvDeactivationService = new CsvDeactivationService(mapper, jdbc, metamodelRepo, records,
                deactivationService, transactions.getTransactionManager());
        recordExportService = new RecordExportService(mapper, metamodelRepo, records,
                masker, 1000);
        dataQualityService = new DataQualityService(mapper, dataQualityRepository,
                metamodelRepo, records, transactions.getTransactionManager(), 1000, 1000);
        activationService = new RecordActivationService(
                mapper, records, outbox, stewardTaskService, transactions.getTransactionManager());
        recordController = new RecordController(
                createRequestService, updateRecordService, deactivationService, records, metamodelRepo,
                masker, mapper);

        // Сущность legal_entity: ИНН — match key + unique + regex
        metamodelService.createEntity("legal_entity", "Юридическое лицо", "flat", "LE");
        metamodelService.addAttribute("legal_entity", new AttributeSpec(
                "inn", "ИНН", "string", true, true, true, false, false,
                null, null, null, null, "{\"regex\": \"^\\\\d{10}$\"}"));
        metamodelService.addAttribute("legal_entity", new AttributeSpec(
                "name_full", "Полное наименование", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.publish("legal_entity");
    }

    @AfterEach
    void tearDown() throws Exception {
        if (pg != null) {
            pg.close();
        }
    }

    @Test
    void describeSupportsMissingPublishedOrDraft() {
        metamodelService.createEntity("new_entity", "Новая сущность", "flat", "NE");

        var initial = metamodelService.describe("new_entity");
        assertNull(initial.get("published"));
        assertNotNull(initial.get("draft"));

        metamodelService.addAttribute("new_entity", new AttributeSpec(
                "name", "Наименование", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.publish("new_entity");

        var published = metamodelService.describe("new_entity");
        assertNotNull(published.get("published"));
        assertNull(published.get("draft"));
    }

    @Test
    void metamodelHistoryContainsAllVersionsAndAttributes() {
        metamodelService.createDraft("legal_entity");
        metamodelService.deleteAttribute("legal_entity", "inn");
        metamodelService.publish("legal_entity");

        var history = metamodelService.versions("legal_entity");

        assertEquals(List.of(2, 1), history.stream()
                .map(MetamodelService.EntityVersionHistory::version).toList());
        assertEquals(List.of("published", "superseded"), history.stream()
                .map(MetamodelService.EntityVersionHistory::status).toList());
        assertTrue(history.stream().allMatch(version -> version.publishedAt() != null));
        assertEquals(1, history.get(0).attributes().size());
        assertEquals(2, history.get(1).attributes().size());
        assertNull(history.get(0).validTo());
        assertEquals(history.get(0).publishedAt(), history.get(1).validTo());
        assertThrows(ApiException.NotFound.class, () -> metamodelService.versions("missing_entity"));
    }

    @Test
    void deleteDraftRemovesDraftVersionButKeepsPublished() throws Exception {
        metamodelService.createDraft("legal_entity");
        metamodelService.deleteAttribute("legal_entity", "inn");
        assertNotNull(metamodelService.describe("legal_entity").get("draft"));

        int deleted = metamodelService.deleteDraft("legal_entity");

        assertEquals(2, deleted);
        assertNull(metamodelService.describe("legal_entity").get("draft"));
        assertNotNull(metamodelService.describe("legal_entity").get("published"));
        assertEquals(2, descriptionAttributes("legal_entity", "published").size());
        assertThrows(ApiException.NotFound.class, () -> metamodelService.deleteDraft("legal_entity"));
    }

    @Test
    void createDraftCopiesPublishedAttributesAndCanBePublishedDirectly() {
        jdbc.update("""
                INSERT INTO composed_type (code, name, fields) VALUES ('draft_address', 'Адрес', ?::jsonb)
                """, "[{\"code\":\"city\",\"name\":\"Город\",\"data_type\":\"string\"}]");
        jdbc.update("""
                INSERT INTO data_type (code, name, kind, status, fields)
                SELECT code, name, 'composed', 'active', fields FROM composed_type WHERE code = 'draft_address'
                """);
        metamodelService.createEntity("draft_schema", "Схема для копирования", "flat", "DS");
        metamodelService.addAttribute("draft_schema", new AttributeSpec(
                "code", "Код", "string", true, true, true, false, false,
                null, null, null, null, "{\"regex\":\"^[A-Z]+$\",\"rules\":[{\"type\":\"checksum\"}]}"));
        metamodelService.addAttribute("draft_schema", new AttributeSpec(
                "category", "Категория", "enum", false, false, false, true, true,
                null, "[\"one\",\"two\"]", null, null, null));
        metamodelService.addAttribute("draft_schema", new AttributeSpec(
                "owner", "Владелец", "ref", false, false, false, false, true,
                "[\"legal_entity\"]", null, null, null, null));
        metamodelService.addAttribute("draft_schema", new AttributeSpec(
                "address", "Адрес", "composed", false, false, false, false, true,
                null, null, null, "draft_address", null));
        metamodelService.publish("draft_schema");
        List<AttributeSpec> published = descriptionAttributes("draft_schema", "published")
                .stream().map(this::attributeSpec).toList();

        assertEquals(2, metamodelService.createDraft("draft_schema"));

        List<AttributeView> copied = descriptionAttributes("draft_schema", "draft");
        assertEquals(published, copied.stream().map(this::attributeSpec).toList());
        assertTrue(copied.stream().noneMatch(AttributeView::deprecated));
        assertEquals(2, metamodelService.publish("draft_schema"));
        assertEquals(published, descriptionAttributes("draft_schema", "published")
                .stream().map(this::attributeSpec).toList());
        assertEquals("superseded", metamodelService.versions("draft_schema").get(1).status());
    }

    @Test
    void saveDraftStoresWholeEditedVersionInOneCall() throws Exception {
        List<AttributeSpec> published = descriptionAttributes("legal_entity", "published")
                .stream().map(this::attributeSpec).toList();
        AttributeSpec editedInn = new AttributeSpec(
                "inn", "ИНН (изменён)", "string", false, false, false, false, false,
                null, null, null, null, null);
        AttributeSpec added = new AttributeSpec(
                "comment", "Комментарий", "string", false, false, false, false, false,
                null, null, null, null, null);

        assertEquals(2, metamodelService.saveDraft("legal_entity", List.of(editedInn, added)));

        List<AttributeSpec> saved = descriptionAttributes("legal_entity", "draft")
                .stream().map(this::attributeSpec).toList();
        assertEquals(List.of(added, editedInn), saved.stream()
                .sorted(java.util.Comparator.comparing(AttributeSpec::code)).toList());
        assertEquals(published, descriptionAttributes("legal_entity", "published")
                .stream().map(this::attributeSpec).toList());

        assertEquals(2, metamodelService.saveDraft("legal_entity", List.of(editedInn)));
        assertEquals(List.of(editedInn), descriptionAttributes("legal_entity", "draft")
                .stream().map(this::attributeSpec).toList());
        assertThrows(ApiException.Conflict.class, () -> metamodelService.saveDraft(
                "legal_entity", List.of(editedInn, editedInn)));
    }

    @Test
    void draftAttributesCanBeUpdatedAndDeletedWithoutTouchingPublished() throws Exception {
        List<AttributeSpec> published = descriptionAttributes("legal_entity", "published")
                .stream().map(this::attributeSpec).toList();
        AttributeSpec update = new AttributeSpec(
                "inn", "ИНН организации", "string", false, false, false, true, false,
                null, null, null, null, "{\"regex\":\"^\\\\d{10}$\"}");
        assertThrows(ApiException.Conflict.class,
                () -> metamodelService.updateAttribute("legal_entity", "inn", update));
        assertThrows(ApiException.Conflict.class,
                () -> metamodelService.deleteAttribute("legal_entity", "inn"));

        metamodelService.createDraft("legal_entity");
        var mismatch = assertThrows(ApiException.class, () -> metamodelService.updateAttribute(
                "legal_entity", "inn", new AttributeSpec(
                        "other", "Другой код", "string", true, false, false, false, false,
                        null, null, null, null, null)));
        assertEquals(ApiException.class, mismatch.getClass());
        assertEquals("код атрибута в пути и теле не совпадает", mismatch.getMessage());
        assertThrows(ApiException.NotFound.class, () -> metamodelService.updateAttribute(
                "legal_entity", "missing", new AttributeSpec(
                        "missing", "Отсутствует", "string", false, false, false, false, false,
                        null, null, null, null, null)));
        assertThrows(ApiException.NotFound.class,
                () -> metamodelService.updateAttribute("missing_entity", "inn", update));
        assertThrows(ApiException.NotFound.class,
                () -> metamodelService.deleteAttribute("missing_entity", "inn"));

        metamodelService.updateAttribute("legal_entity", "inn", update);
        AttributeView updated = descriptionAttributes("legal_entity", "draft").stream()
                .filter(attribute -> attribute.code().equals("inn")).findFirst().orElseThrow();
        assertEquals("ИНН организации", updated.name());
        assertFalse(updated.required());
        assertFalse(updated.matchKey());
        assertFalse(updated.uniquePerEntity());
        assertTrue(updated.personalData());
        assertEquals(mapper.readTree(update.validation()), mapper.readTree(updated.validation()));
        assertEquals(published, descriptionAttributes("legal_entity", "published")
                .stream().map(this::attributeSpec).toList());

        metamodelService.deleteAttribute("legal_entity", "name_full");
        assertThrows(ApiException.NotFound.class,
                () -> metamodelService.deleteAttribute("legal_entity", "name_full"));
        assertEquals(List.of("inn"), descriptionAttributes("legal_entity", "draft")
                .stream().map(AttributeView::code).toList());
        assertEquals(published, descriptionAttributes("legal_entity", "published")
                .stream().map(this::attributeSpec).toList());

        metamodelService.publish("legal_entity");
        assertThrows(ApiException.Conflict.class,
                () -> metamodelService.updateAttribute("legal_entity", "inn", update));
        assertThrows(ApiException.Conflict.class,
                () -> metamodelService.deleteAttribute("legal_entity", "inn"));
    }

    @Test
    void generatedNamesFitPostgresLimitAndRemainDistinct() {
        String entityCode = "entity_" + "a".repeat(43);
        String firstAttribute = "a".repeat(50);
        String secondAttribute = "a".repeat(49) + "b";
        metamodelService.createEntity(entityCode, "Длинное имя", "flat", "LN");
        metamodelService.addAttribute(entityCode, new AttributeSpec(
                firstAttribute, "Первый", "string", true, false, true, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute(entityCode, new AttributeSpec(
                secondAttribute, "Второй", "string", true, true, false, false, false,
                null, null, null, null, null));

        metamodelService.publish(entityCode);

        Long entityId = jdbc.queryForObject(
                "SELECT id FROM entity WHERE code = ?", Long.class, entityCode);
        List<Map<String, Object>> objects = jdbc.queryForList(
                "SELECT * FROM generated_object WHERE entity_id = ?", entityId);
        assertEquals(7, objects.size());
        assertEquals(7, objects.stream().map(row -> row.get("object_name")).distinct().count());
        assertTrue(objects.stream().allMatch(row ->
                row.get("object_name").toString().getBytes(StandardCharsets.UTF_8).length <= 63));
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM generated_object WHERE entity_id = ? AND object_type = 'index'",
                Integer.class, entityId));
        assertEquals(0, jdbc.queryForObject(
                """
                SELECT COUNT(*) FROM generated_object generated
                WHERE entity_id = ? AND NOT EXISTS (
                    SELECT 1 FROM pg_class object
                    JOIN pg_namespace namespace ON namespace.oid = object.relnamespace
                    WHERE object.relname = generated.object_name
                      AND namespace.nspname = current_schema()
                )
                """,
                Integer.class, entityId));
    }

    @Test
    void publishingRemovesIndexesNoLongerPresentInMetamodel() {
        jdbc.update("DELETE FROM generated_object WHERE entity_id = 1");
        metamodelService.createDraft("legal_entity");
        metamodelService.updateAttribute("legal_entity", "inn", new AttributeSpec(
                "inn", "ИНН", "string", true, true, false, false, false,
                null, null, null, null, null));

        metamodelService.publish("legal_entity");

        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM pg_class WHERE relname = 'uq_1_inn'", Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM pg_class WHERE relname = 'idx_1_inn'", Integer.class));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM generated_object WHERE object_name = 'uq_1_inn'",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM generated_object WHERE object_name = 'idx_1_inn'",
                Integer.class));
        assertEquals(6, jdbc.queryForObject(
                "SELECT COUNT(*) FROM generated_object WHERE entity_id = 1", Integer.class));

        metamodelService.createDraft("legal_entity");
        metamodelService.deleteAttribute("legal_entity", "inn");
        metamodelService.publish("legal_entity");

        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM pg_class WHERE relname = 'idx_1_inn'", Integer.class));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM generated_object WHERE entity_id = 1 AND object_type = 'index'",
                Integer.class));
    }

    @Test
    void indexNamesDoNotCollideAcrossEntities() {
        long entityA = metamodelService.createEntity("a", "Сущность A", "flat", "AA");
        metamodelService.addAttribute("a", new AttributeSpec(
                "name", "Имя", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("a", new AttributeSpec(
                "b_c", "Ключ A", "string", false, false, true, false, false,
                null, null, null, null, null));
        long entityAB = metamodelService.createEntity("a_b", "Сущность AB", "flat", "AB");
        metamodelService.addAttribute("a_b", new AttributeSpec(
                "name", "Имя", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("a_b", new AttributeSpec(
                "c", "Ключ AB", "string", false, false, true, false, false,
                null, null, null, null, null));
        metamodelService.publish("a");
        metamodelService.publish("a_b");

        String indexA = jdbc.queryForObject(
                "SELECT object_name FROM generated_object WHERE entity_id = ? AND object_type = 'index'",
                String.class, entityA);
        String indexAB = jdbc.queryForObject(
                "SELECT object_name FROM generated_object WHERE entity_id = ? AND object_type = 'index'",
                String.class, entityAB);
        assertFalse(indexA.equals(indexAB));
        assertEquals(1, jdbc.queryForObject(
                """
                SELECT COUNT(*) FROM pg_indexes
                WHERE schemaname = current_schema() AND indexname = ? AND tablename = 'record_version_a'
                """, Integer.class, indexA));
        assertEquals(1, jdbc.queryForObject(
                """
                SELECT COUNT(*) FROM pg_indexes
                WHERE schemaname = current_schema() AND indexname = ? AND tablename = 'record_version_a_b'
                """, Integer.class, indexAB));

        metamodelService.createDraft("a_b");
        metamodelService.deleteAttribute("a_b", "c");
        metamodelService.publish("a_b");

        assertEquals(1, jdbc.queryForObject(
                """
                SELECT COUNT(*) FROM pg_indexes
                WHERE schemaname = current_schema() AND indexname = ? AND tablename = 'record_version_a'
                """, Integer.class, indexA));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM generated_object WHERE entity_id = ? AND object_type = 'index'",
                Integer.class, entityAB));
    }

    @Test
    void republishingReplacesLegacyIndexNames() {
        jdbc.execute("""
                CREATE UNIQUE INDEX uq_legal_entity_inn
                ON record_version_legal_entity ((value->>'inn'))
                WHERE status = 'current' AND workflow_status = 'approved' AND record_active
                """);
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM pg_class WHERE relname = 'uq_legal_entity_inn'",
                Integer.class));
        metamodelService.createDraft("legal_entity");
        metamodelService.publish("legal_entity");
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM pg_class WHERE relname = 'uq_legal_entity_inn'",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM pg_class WHERE relname = 'uq_1_inn'",
                Integer.class));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM generated_object WHERE object_name = 'uq_legal_entity_inn'",
                Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM generated_object WHERE object_name = 'uq_1_inn'",
                Integer.class));
    }

    @Test
    void entityPrefixAndNameAreUnique() {
        var prefixConflict = assertThrows(ApiException.Conflict.class, () ->
                metamodelService.createEntity("other_prefix", "Другое юрлицо", "flat", "LE"));
        assertTrue(prefixConflict.getMessage().contains(
                "префикс 'LE' уже используется сущностью legal_entity"));

        var nameConflict = assertThrows(ApiException.Conflict.class, () ->
                metamodelService.createEntity("other_name", "Юридическое лицо", "flat", "ON"));
        assertTrue(nameConflict.getMessage().contains(
                "название уже используется сущностью legal_entity"));
    }

    @Test
    void multipleAndNestedComposedValuesAreValidated() {
        jdbc.update("""
                INSERT INTO composed_type (code, name, fields) VALUES ('phone_test', 'Телефон', ?::jsonb)
                """, """
                [
                  {"code":"kind","name":"Тип","data_type":"enum","required":true,
                   "enum_options":["work","home","mobile"]},
                  {"code":"number","name":"Номер","data_type":"string","required":true,
                   "validation":{"regex":"^[\\\\d+]+$"}}
                ]
                """);
        jdbc.update("""
                INSERT INTO data_type (code, name, kind, status, fields)
                SELECT code, name, 'composed', 'active', fields FROM composed_type WHERE code = 'phone_test'
                """);
        metamodelService.createEntity("validated_contact", "Проверяемый контакт", "flat", "VC");
        metamodelService.addAttribute("validated_contact", new AttributeSpec(
                "phones", "Телефоны", "composed", true, false, false, false, true,
                null, null, null, "phone_test", null));
        metamodelService.addAttribute("validated_contact", new AttributeSpec(
                "aliases", "Псевдонимы", "string", false, false, false, false, true,
                null, null, null, null, null));
        metamodelService.addAttribute("validated_contact", new AttributeSpec(
                "category", "Категория", "enum", false, false, false, false, false,
                null, "[\"work\",\"home\"]", null, null, null));
        metamodelService.publish("validated_contact");

        var valid = createRequestService.handle(new CreateRequest(
                "erp", "phones-valid", "validated_contact",
                Map.of("phones", List.of(
                        Map.of("kind", "work", "number", "+74951234567"),
                        Map.of("kind", "mobile", "number", "89161234567")),
                        "aliases", List.of("основной", "рабочий"))));
        assertEquals("OK_NEW", valid.result());

        var invalid = createRequestService.handle(new CreateRequest(
                "erp", "phones-invalid", "validated_contact",
                Map.of("phones", List.of(Map.of(
                        "kind", "personal", "number", "+7 (495) 123-45-67", "extra", "unknown")),
                        "aliases", "не массив", "category", List.of("work"))));
        assertEquals("REJECTED", invalid.result());
        assertTrue(invalid.errors().stream().anyMatch(error ->
                error.contains("phones[0]") && error.contains("неизвестное поле: extra")));
        assertTrue(invalid.errors().stream().anyMatch(error ->
                error.contains("phones[0].number") && error.contains("regex")));
        assertTrue(invalid.errors().stream().anyMatch(error ->
                error.contains("phones[0].kind") && error.contains("enum")));
        assertTrue(invalid.errors().contains("атрибут aliases: значение должно быть JSON-массивом"));
        assertTrue(invalid.errors().contains(
                "атрибут category: массив запрещён для немножественного атрибута"));

        var missingNested = createRequestService.handle(new CreateRequest(
                "erp", "phones-missing-nested", "validated_contact",
                Map.of("phones", List.of(Map.of("kind", "work")))));
        assertEquals("REJECTED", missingNested.result());
        assertTrue(missingNested.errors().stream().anyMatch(error ->
                error.contains("phones[0]") && error.contains("обязательное поле отсутствует: number")));

        var notArray = createRequestService.handle(new CreateRequest(
                "erp", "phones-not-array", "validated_contact",
                Map.of("phones", Map.of("kind", "work", "number", "123"))));
        assertEquals("REJECTED", notArray.result());
        assertTrue(notArray.errors().contains("атрибут phones: значение должно быть JSON-массивом"));
    }

    @Test
    void requiredAndDateTimestampValidationRejectsEmptyAndMalformedValues() {
        metamodelService.createEntity("strict_values", "Строгая валидация", "flat", "SV");
        metamodelService.addAttribute("strict_values", new AttributeSpec(
                "code", "Код", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("strict_values", new AttributeSpec(
                "tags", "Теги", "string", true, false, false, false, true,
                null, null, null, null, null));
        metamodelService.addAttribute("strict_values", new AttributeSpec(
                "birth_date", "Дата рождения", "date", false, false, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("strict_values", new AttributeSpec(
                "seen_at", "Время последнего контакта", "timestamp", false, false, false, false, false,
                null, null, null, null, null));
        metamodelService.publish("strict_values");

        var invalid = createRequestService.handle(new CreateRequest(
                "erp", "strict-invalid", "strict_values",
                Map.of("code", "   ", "tags", List.of(),
                        "birth_date", "2026-02-30", "seen_at", "2026-12-10T25:00")));
        assertEquals("REJECTED", invalid.result());
        assertTrue(invalid.errors().contains("обязательный атрибут отсутствует: code"));
        assertTrue(invalid.errors().contains("обязательный атрибут отсутствует: tags"));
        assertTrue(invalid.errors().stream().anyMatch(error ->
                error.contains("birth_date") && error.contains("неверный формат даты")));
        assertTrue(invalid.errors().stream().anyMatch(error ->
                error.contains("seen_at") && error.contains("неверный формат timestamp")));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM record WHERE entity_id = "
                + "(SELECT id FROM entity WHERE code = 'strict_values')", Integer.class));

        var localTimestamp = createRequestService.handle(new CreateRequest(
                "erp", "strict-local", "strict_values",
                Map.of("code", "A", "tags", List.of("x"), "birth_date", "2026-12-10",
                        "seen_at", "2026-12-10T12:30")));
        assertEquals("OK_NEW", localTimestamp.result());
        var offsetTimestamp = createRequestService.handle(new CreateRequest(
                "erp", "strict-offset", "strict_values",
                Map.of("code", "B", "tags", List.of("y"),
                        "seen_at", "2026-12-10T12:30:00+03:00")));
        assertEquals("OK_NEW", offsetTimestamp.result());

        var blankOptionalDate = createRequestService.handle(new CreateRequest(
                "erp", "strict-blank-date", "strict_values",
                Map.of("code", "C", "tags", List.of("z"), "birth_date", "")));
        assertEquals("REJECTED", blankOptionalDate.result());
        assertTrue(blankOptionalDate.errors().stream().anyMatch(error ->
                error.contains("birth_date") && error.contains("неверный формат даты")));
    }

    @Test
    void keyFlagsAreRejectedForMultipleAndComposedButWorkForScalars() {
        metamodelService.createComposedType("key_addr", "Адрес ключа",
                "[{\"code\":\"city\",\"name\":\"Город\",\"data_type\":\"string\"}]");
        long entityId = metamodelService.createEntity("key_rules", "Правила ключей", "flat", "KR");

        var multipleMatch = assertThrows(ApiException.class, () -> metamodelService.addAttribute(
                "key_rules", new AttributeSpec("multi_match", "Множественный match", "string",
                        false, true, false, false, true, null, null, null, null, null)));
        assertTrue(multipleMatch.getMessage().contains("match_key не поддерживается"));
        assertTrue(multipleMatch.getMessage().contains("multiple=true"));
        var multipleUnique = assertThrows(ApiException.class, () -> metamodelService.addAttribute(
                "key_rules", new AttributeSpec("multi_unique", "Множественный unique", "string",
                        false, false, true, false, true, null, null, null, null, null)));
        assertTrue(multipleUnique.getMessage().contains("unique_per_entity не поддерживается"));
        assertTrue(multipleUnique.getMessage().contains("multiple=true"));
        var composedMatch = assertThrows(ApiException.class, () -> metamodelService.addAttribute(
                "key_rules", new AttributeSpec("composed_match", "Составной match", "composed",
                        false, true, false, false, false, null, null, null, "key_addr", null)));
        assertTrue(composedMatch.getMessage().contains("match_key не поддерживается"));
        assertTrue(composedMatch.getMessage().contains("типа composed"));
        var composedUnique = assertThrows(ApiException.class, () -> metamodelService.addAttribute(
                "key_rules", new AttributeSpec("composed_unique", "Составной unique", "composed",
                        false, false, true, false, false, null, null, null, "key_addr", null)));
        assertTrue(composedUnique.getMessage().contains("unique_per_entity не поддерживается"));
        assertTrue(composedUnique.getMessage().contains("типа composed"));

        metamodelService.addAttribute("key_rules", new AttributeSpec(
                "s_key", "Строковый ключ", "string", false, true, true, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("key_rules", new AttributeSpec(
                "i_key", "Целочисленный ключ", "integer", false, true, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("key_rules", new AttributeSpec(
                "d_key", "Дата-ключ", "date", false, false, true, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("key_rules", new AttributeSpec(
                "e_key", "Enum-ключ", "enum", false, true, false, false, false,
                null, "[\"red\",\"blue\"]", null, null, null));
        metamodelService.addAttribute("key_rules", new AttributeSpec(
                "r_key", "Ref-ключ", "ref", false, false, true, false, false,
                "[\"legal_entity\"]", null, null, null, null));
        metamodelService.publish("key_rules");

        List<String> indexes = jdbc.queryForList(
                "SELECT object_name FROM generated_object WHERE entity_id = ? AND object_type = 'index'",
                String.class, entityId);
        assertEquals(5, indexes.size());
        assertTrue(indexes.stream().anyMatch(name -> name.startsWith("idx_")));
        assertTrue(indexes.stream().anyMatch(name -> name.startsWith("uq_")));
    }

    @Test
    void createNormalizesExplicitNullsLikeUpdate() throws Exception {
        metamodelService.createComposedType("null_addr", "Адрес", """
                [
                  {"code":"city","name":"Город","data_type":"string"},
                  {"code":"street","name":"Улица","data_type":"string"}
                ]
                """);
        long entityId = metamodelService.createEntity("null_norm", "Нормализация null", "flat", "NN");
        metamodelService.addAttribute("null_norm", new AttributeSpec(
                "name", "Имя", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("null_norm", new AttributeSpec(
                "note", "Заметка", "string", false, false, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("null_norm", new AttributeSpec(
                "address", "Адрес", "composed", false, false, false, false, false,
                null, null, null, "null_addr", null));
        metamodelService.publish("null_norm");

        Map<String, Object> address = new LinkedHashMap<>();
        address.put("city", null);
        address.put("street", "Ленина");
        Map<String, Object> attributes = new LinkedHashMap<>();
        attributes.put("name", "A");
        attributes.put("note", null);
        attributes.put("address", address);
        var created = createRequestService.handle(new CreateRequest(
                "erp", "null-norm-1", "null_norm", attributes));
        assertEquals("OK_NEW", created.result());

        var record = records.findByGoldenKey(entityId, created.golden_key()).orElseThrow();
        JsonNode stored = mapper.readTree(records.findCurrentVersion(record).orElseThrow().value());
        assertFalse(stored.has("note"));
        assertFalse(stored.get("address").has("city"));
        assertEquals("Ленина", stored.get("address").get("street").asText());
        JsonNode payload = mapper.readTree(jdbc.queryForObject(
                "SELECT payload::text FROM outbox_event WHERE entity_type = 'null_norm' AND event_type = 'Created'",
                String.class));
        assertFalse(payload.get("attributes").has("note"));
        assertFalse(payload.get("attributes").get("address").has("city"));

        Map<String, Object> missingRequired = new LinkedHashMap<>();
        missingRequired.put("name", null);
        var rejected = createRequestService.handle(new CreateRequest(
                "erp", "null-norm-2", "null_norm", missingRequired));
        assertEquals("REJECTED", rejected.result());
        assertTrue(rejected.errors().contains("обязательный атрибут отсутствует: name"));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record WHERE entity_id = ?", Integer.class, entityId));
    }

    @Test
    void archivedTypesCannotBeUsedAndRegistryTracksTypeCodes() {
        metamodelService.createEnumType("status_test", "Статус", List.of("active", "closed"));
        metamodelService.createComposedType("address_test", "Адрес",
                "[{\"code\":\"city\",\"name\":\"Город\",\"data_type\":\"string\"}]");
        metamodelService.createEntity("typed_entity", "Типизированная сущность", "flat", "TE");
        metamodelService.addAttribute("typed_entity", new AttributeSpec(
                "status", "Статус", "enum", false, false, false, false, false,
                null, null, "status_test", null, null));
        metamodelService.addAttribute("typed_entity", new AttributeSpec(
                "address", "Адрес", "composed", false, false, false, false, false,
                null, null, null, "address_test", null));

        // Реестр знает типы, атрибуты ссылаются на них через type_code.
        assertEquals("enum", jdbc.queryForObject(
                "SELECT kind FROM data_type WHERE code = 'status_test'", String.class));
        assertEquals("composed", jdbc.queryForObject(
                "SELECT kind FROM data_type WHERE code = 'address_test'", String.class));
        assertEquals("status_test", jdbc.queryForObject(
                "SELECT type_code FROM attribute WHERE code = 'status'", String.class));
        assertEquals("address_test", jdbc.queryForObject(
                "SELECT type_code FROM attribute WHERE code = 'address'", String.class));

        metamodelService.archiveEnumType("status_test");
        metamodelService.archiveComposedType("address_test");
        assertEquals("archived", jdbc.queryForObject(
                "SELECT status FROM data_type WHERE code = 'status_test'", String.class));
        assertEquals("archived", jdbc.queryForObject(
                "SELECT status FROM data_type WHERE code = 'address_test'", String.class));

        // Архивные типы нельзя использовать в новых атрибутах.
        assertThrows(ApiException.class, () -> metamodelService.addAttribute("typed_entity", new AttributeSpec(
                "status_archived", "Статус", "enum", false, false, false, false, false,
                null, null, "status_test", null, null)));
        assertThrows(ApiException.class, () -> metamodelService.addAttribute("typed_entity", new AttributeSpec(
                "address_archived", "Адрес", "composed", false, false, false, false, false,
                null, null, null, "address_test", null)));

        // После восстановления типы снова доступны.
        metamodelService.unarchiveEnumType("status_test");
        metamodelService.unarchiveComposedType("address_test");
        assertEquals("active", jdbc.queryForObject(
                "SELECT status FROM data_type WHERE code = 'status_test'", String.class));
        metamodelService.addAttribute("typed_entity", new AttributeSpec(
                "status_active", "Статус", "enum", false, false, false, false, false,
                null, null, "status_test", null, null));
    }

    @Test
    void typeCodesCannotShadowPrimitivesAndComposedFieldMetadataIsPreserved() {
        assertThrows(ApiException.Conflict.class, () ->
                metamodelService.createEnumType("string", "Подмена примитива", List.of("a")));
        assertThrows(ApiException.Conflict.class, () ->
                metamodelService.createComposedType("date", "Подмена даты",
                        "[{\"code\":\"value\",\"name\":\"Значение\",\"data_type\":\"string\"}]"));
        assertEquals("primitive", jdbc.queryForObject(
                "SELECT kind FROM data_type WHERE code = 'string'", String.class));

        metamodelService.createEnumType("choice_test", "Выбор", List.of("a", "b"));
        assertThrows(ApiException.Conflict.class, () ->
                metamodelService.createComposedType("choice_test", "Конфликт с enum",
                        "[{\"code\":\"value\",\"name\":\"Значение\",\"data_type\":\"string\"}]"));

        String fields = """
                [
                  {"code":"kind","name":"Тип","data_type":"enum","enum_options":["work","home"]},
                  {"code":"phone","name":"Телефон","data_type":"string",
                   "validation":{"regex":"^\\\\+?\\\\d+$"}}
                ]
                """;
        metamodelService.createComposedType("contact_test", "Контакт", fields);
        var created = metamodelService.composedTypes().stream()
                .filter(type -> type.code().equals("contact_test")).findFirst().orElseThrow();
        assertTrue(created.fields().contains("enum_options"));
        assertTrue(created.fields().contains("validation"));
        assertTrue(created.fields().contains("work"));

        metamodelService.updateComposedType("contact_test", "Контакт обновлён", fields);
        var updated = metamodelService.composedTypes().stream()
                .filter(type -> type.code().equals("contact_test")).findFirst().orElseThrow();
        assertTrue(updated.fields().contains("enum_options"));
        assertTrue(updated.fields().contains("validation"));
    }

    @Test
    void maskingPoliciesHideValuesOnReadWithoutChangingStoredData() {
        metamodelService.createComposedType("mask_address", "Адрес", """
                [
                  {"code":"city","name":"Город","data_type":"string"},
                  {"code":"street","name":"Улица","data_type":"string"},
                  {"code":"zip","name":"Индекс","data_type":"string"}
                ]
                """);
        metamodelService.createEntity("masked_person", "Человек", "flat", "MPS");
        metamodelService.addAttribute("masked_person", new AttributeSpec(
                "full_name", "ФИО", "string", false, false, false, true, false,
                null, null, null, null, null, "full", null));
        metamodelService.addAttribute("masked_person", new AttributeSpec(
                "age", "Возраст", "integer", false, false, false, false, false,
                null, null, null, null, null, "full", null));
        metamodelService.addAttribute("masked_person", new AttributeSpec(
                "address", "Адрес", "composed", false, false, false, false, false,
                null, null, null, "mask_address", null, "partial", "[\"street\"]"));
        metamodelService.addAttribute("masked_person", new AttributeSpec(
                "note", "Заметка", "string", false, false, false, false, false,
                null, null, null, null, null, "none", null));
        metamodelService.publish("masked_person");

        var created = createRequestService.handle(new CreateRequest(
                "erp", "mask-1", "masked_person",
                Map.of("full_name", "Иванов Иван", "age", 42,
                        "address", Map.of("city", "Иркутск", "street", "Ленина", "zip", "664000"),
                        "note", "видно")));
        assertEquals("OK_NEW", created.result());

        JsonNode current = (JsonNode) recordController.getCurrent(
                "masked_person", created.golden_key()).get("attributes");
        assertEquals("***", current.get("full_name").asText());
        assertEquals("***", current.get("age").asText());
        assertEquals("***", current.get("address").get("street").asText());
        assertEquals("Иркутск", current.get("address").get("city").asText());
        assertEquals("664000", current.get("address").get("zip").asText());
        assertEquals("видно", current.get("note").asText());

        // Маскирование только выходное: в БД значение остаётся полным.
        assertEquals("Иванов Иван", jdbc.queryForObject("""
                SELECT rv.value->>'full_name'
                FROM record_version rv
                JOIN record r ON r.id = rv.record_id AND r.entity_id = rv.entity_id
                WHERE r.golden_key = ?
                """, String.class, created.golden_key()));

        // Список и история версий маскируются так же, как current-чтение.
        var list = recordController.list("masked_person", 50, null, null, Map.of());
        assertEquals("***", list.items().get(0).attributes().get("full_name").asText());
        var versions = recordController.versions("masked_person", created.golden_key());
        assertEquals("***", versions.get(0).attributes().get("full_name").asText());

        // HTTP-лента outbox маскирует attributes по версии метамодели события,
        // а сохранённый payload в БД остаётся полным.
        var events = outboxController.list("masked_person", 10);
        assertEquals(1, events.size());
        JsonNode outboxAttributes = events.get(0).payload().get("attributes");
        assertEquals("***", outboxAttributes.get("full_name").asText());
        assertEquals("***", outboxAttributes.get("address").get("street").asText());
        assertEquals("Иркутск", outboxAttributes.get("address").get("city").asText());
        assertTrue(jdbc.queryForObject(
                "SELECT payload::text FROM outbox_event WHERE entity_type = 'masked_person'",
                String.class).contains("Иванов Иван"));

        // Частичное маскирование допустимо только для composed и только по полям типа.
        metamodelService.createDraft("masked_person");
        assertThrows(ApiException.class, () -> metamodelService.addAttribute("masked_person",
                new AttributeSpec("bad_full", "Плохо", "string", false, false, false, false, false,
                        null, null, null, null, null, "partial", "[\"street\"]")));
        assertThrows(ApiException.class, () -> metamodelService.addAttribute("masked_person",
                new AttributeSpec("bad_address", "Плохо", "composed", false, false, false, false, false,
                        null, null, null, "mask_address", null, "partial", "[\"unknown_field\"]")));
    }

    @Test
    void createRequestRejectsReadMaskButAllowsItInUnmaskedField() {
        metamodelService.createComposedType("guard_addr", "Адрес маски", """
                [
                  {"code":"city","name":"Город","data_type":"string"},
                  {"code":"street","name":"Улица","data_type":"string"}
                ]
                """);
        metamodelService.createEntity("mask_guard", "Проверка маски", "flat", "MG");
        metamodelService.addAttribute("mask_guard", new AttributeSpec(
                "name", "Имя", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("mask_guard", new AttributeSpec(
                "secret", "Секрет", "string", true, false, false, true, false,
                null, null, null, null, null, "full", null));
        metamodelService.addAttribute("mask_guard", new AttributeSpec(
                "addresses", "Адреса", "composed", false, false, false, false, true,
                null, null, null, "guard_addr", null, "partial", "[\"city\"]"));
        metamodelService.publish("mask_guard");

        var maskedCreate = createRequestService.handle(new CreateRequest(
                "erp", "mask-guard-1", "mask_guard",
                Map.of("name", "A", "secret", "***")));
        assertEquals("REJECTED", maskedCreate.result());
        assertTrue(maskedCreate.errors().stream().anyMatch(error -> error.contains("маской чтения")));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record WHERE entity_id = (SELECT id FROM entity WHERE code = 'mask_guard')",
                Integer.class));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE entity_type = 'mask_guard'", Integer.class));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM create_pending_request WHERE entity_code = 'mask_guard'", Integer.class));

        var maskedPartial = createRequestService.handle(new CreateRequest(
                "erp", "mask-guard-2", "mask_guard",
                Map.of("name", "B", "secret", "real",
                        "addresses", List.of(Map.of("city", "***", "street", "Ленина")))));
        assertEquals("REJECTED", maskedPartial.result());
        assertTrue(maskedPartial.errors().stream().anyMatch(error -> error.contains("маской чтения")));

        var unmaskedLiteral = createRequestService.handle(new CreateRequest(
                "erp", "mask-guard-3", "mask_guard",
                Map.of("name", "C", "secret", "real",
                        "addresses", List.of(Map.of("city", "Москва", "street", "***")))));
        assertEquals("OK_NEW", unmaskedLiteral.result());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record WHERE entity_id = (SELECT id FROM entity WHERE code = 'mask_guard')",
                Integer.class));
    }

    @Test
    void csvCreateAndUpdateRejectReadMask() {
        metamodelService.createEntity("csv_mask", "CSV маски", "flat", "CM");
        metamodelService.addAttribute("csv_mask", new AttributeSpec(
                "name", "Имя", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("csv_mask", new AttributeSpec(
                "secret", "Секрет", "string", true, false, false, true, false,
                null, null, null, null, null, "full", null));
        metamodelService.publish("csv_mask");

        MockMultipartFile createFile = new MockMultipartFile(
                "file", "mask-create.csv", "text/csv", """
                        name,secret
                        A,***
                        B,valid
                        """.getBytes(StandardCharsets.UTF_8));
        var createReport = csvImportService.importCsv(createFile, "erp", "csv_mask");
        assertEquals(2, createReport.total());
        assertEquals(1, createReport.succeeded());
        assertEquals(1, createReport.rejected());
        assertEquals("REJECTED", createReport.rows().get(0).result());
        assertEquals("OK_NEW", createReport.rows().get(1).result());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record WHERE entity_id = (SELECT id FROM entity WHERE code = 'csv_mask')",
                Integer.class));

        MockMultipartFile updateFile = new MockMultipartFile(
                "file", "mask-update.csv", "text/csv", """
                        golden_key,name,secret
                        CM-000001,B,***
                        """.getBytes(StandardCharsets.UTF_8));
        var updateReport = csvUpdateService.importCsv(
                updateFile, "erp", "csv_mask", "steward", "проверка маски");
        assertEquals(1, updateReport.total());
        assertEquals(1, updateReport.rejected());
        assertEquals("REJECTED", updateReport.rows().get(0).result());
        assertTrue(updateReport.rows().get(0).errors().stream()
                .anyMatch(error -> error.contains("маской чтения")));
        assertEquals(1, jdbc.queryForObject(
                "SELECT version FROM record_version WHERE record_id = "
                        + "(SELECT id FROM record WHERE entity_id = (SELECT id FROM entity WHERE code = 'csv_mask')) "
                        + "AND entity_id = (SELECT id FROM entity WHERE code = 'csv_mask')",
                Integer.class));
    }

    @Test
    void stewardReplaceKeyRejectsReadMaskAndCreateResolvedRejectsLegacyMask() {
        metamodelService.createEntity("mask_key", "Маскированный ключ", "flat", "MK");
        metamodelService.addAttribute("mask_key", new AttributeSpec(
                "code", "Код", "string", true, true, false, true, false,
                null, null, null, null, null, "full", null));
        metamodelService.publish("mask_key");
        createRequestService.handle(new CreateRequest(
                "erp", "mask-key-1", "mask_key", Map.of("code", "7707083893")));
        transactions.executeWithoutResult(status -> deactivationService.handle(
                "mask_key", "MK-000001",
                new DeactivationService.DeactivateRequest("erp", "mask-key-archive",
                        "steward", "архив")));
        CreateRequest pendingRequest = new CreateRequest(
                "erp", "mask-key-2", "mask_key", Map.of("code", "7707083893"));
        assertEquals("PENDING", createRequestService.handle(pendingRequest).result());
        var queued = pendingRequests.list("pending", 100).get(0);

        var replaceError = assertThrows(ApiException.Unprocessable.class, () ->
                transactions.executeWithoutResult(status -> stewardService.replaceKey(
                        queued.id(), "steward", "неверный ключ", "***")));
        assertTrue(replaceError.getMessage().contains("маской чтения"));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record_version WHERE entity_id = "
                        + "(SELECT id FROM entity WHERE code = 'mask_key')", Integer.class));
        assertEquals("pending", pendingRequests.find(queued.id()).orElseThrow().status());

        assertThrows(ApiException.Unprocessable.class, () ->
                transactions.executeWithoutResult(status -> createRequestService.createResolved(
                        new CreateRequest("erp", "legacy-pending", "mask_key",
                                Map.of("code", "***")))));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record_version WHERE entity_id = "
                        + "(SELECT id FROM entity WHERE code = 'mask_key')", Integer.class));
    }

    @Test
    void pendingRequestHttpProjectionMasksAttributesWhileDbKeepsFull() throws Exception {
        metamodelService.createEntity("pending_mask", "Маска очереди", "flat", "PM");
        metamodelService.addAttribute("pending_mask", new AttributeSpec(
                "inn", "ИНН", "string", true, true, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("pending_mask", new AttributeSpec(
                "full_name", "ФИО", "string", false, false, false, false, false,
                null, null, null, null, null, "full", null));
        metamodelService.publish("pending_mask");

        createRequestService.handle(new CreateRequest(
                "erp", "pm-1", "pending_mask", Map.of("inn", "7707083893", "full_name", "Иванов Иван")));
        transactions.executeWithoutResult(status -> deactivationService.handle(
                "pending_mask", "PM-000001",
                new DeactivationService.DeactivateRequest("erp", "pm-arch", "steward", "архив")));
        var pendingResponse = createRequestService.handle(new CreateRequest(
                "erp", "pm-2", "pending_mask",
                Map.of("inn", "7707083893", "full_name", "Петров Пётр")));
        assertEquals("PENDING", pendingResponse.result());

        assertTrue(jdbc.queryForObject(
                "SELECT attributes::text FROM create_pending_request WHERE entity_code = 'pending_mask'",
                String.class).contains("Петров Пётр"));
        var raw = pendingRequests.list("pending", 100).get(0);
        assertTrue(raw.attributes().contains("Петров Пётр"));

        var list = stewardController.list("pending", 100);
        assertEquals(1, list.size());
        JsonNode masked = mapper.readTree(list.get(0).attributes());
        assertEquals("7707083893", masked.get("inn").asText());
        assertEquals("***", masked.get("full_name").asText());

        var resolved = transactions.execute(status -> stewardController.reactivate(
                list.get(0).id(), new StewardController.DecisionRequest("steward", "подтверждено")));
        JsonNode decisionMasked = mapper.readTree(resolved.attributes());
        assertEquals("***", decisionMasked.get("full_name").asText());
        assertEquals("resolved", resolved.status());
        assertEquals("reactivated", resolved.resolution());
    }

    @Test
    void patchMergesPartialSnapshotPreservesMaskedFieldsAndRejectsReadMask() throws Exception {
        metamodelService.createComposedType("patch_addr", "Адрес", """
                [
                  {"code":"city","name":"Город","data_type":"string"},
                  {"code":"street","name":"Улица","data_type":"string"}
                ]
                """);
        metamodelService.createEntity("patch_entity", "Patch-сущность", "flat", "PA");
        metamodelService.addAttribute("patch_entity", new AttributeSpec(
                "name", "Имя", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("patch_entity", new AttributeSpec(
                "secret", "Секрет", "string", false, false, false, false, false,
                null, null, null, null, null, "full", null));
        metamodelService.addAttribute("patch_entity", new AttributeSpec(
                "note", "Заметка", "string", false, false, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("patch_entity", new AttributeSpec(
                "address", "Адрес", "composed", false, false, false, false, false,
                null, null, null, "patch_addr", null, "partial", "[\"street\"]"));
        metamodelService.publish("patch_entity");

        var created = createRequestService.handle(new CreateRequest(
                "erp", "patch-1", "patch_entity",
                Map.of("name", "Исходное", "secret", "s3cr3t", "note", "заметка",
                        "address", Map.of("city", "Химки", "street", "Ленина"))));
        assertEquals("OK_NEW", created.result());
        String key = created.golden_key();

        transactions.executeWithoutResult(status -> updateRecordService.handlePatch(
                "patch_entity", key, new UpdateRequest(
                        1, "erp", "patch-2", "steward", "частичное изменение", null,
                        Map.of("name", "Новое имя", "address", Map.of("city", "Москва")))));

        // Проверяем сохранённый jsonb через повторное чтение.
        var currentRecord = records.findByGoldenKey(entityId("patch_entity"), key).orElseThrow();
        var stored = mapper.readTree(records.findCurrentVersion(currentRecord).orElseThrow().value());
        assertEquals("Новое имя", stored.get("name").asText());
        assertEquals("s3cr3t", stored.get("secret").asText());
        assertEquals("заметка", stored.get("note").asText());
        assertEquals("Москва", stored.get("address").get("city").asText());
        assertEquals("Ленина", stored.get("address").get("street").asText());
        String updatedPayload = jdbc.queryForObject(
                "SELECT payload::text FROM outbox_event WHERE event_type = 'Updated' "
                        + "ORDER BY occurred_at DESC LIMIT 1", String.class);
        assertTrue(updatedPayload.contains("s3cr3t"));
        assertTrue(updatedPayload.contains("Ленина"));

        var maskedPatch = assertThrows(ApiException.Unprocessable.class, () ->
                transactions.executeWithoutResult(status -> updateRecordService.handlePatch(
                        "patch_entity", key, new UpdateRequest(
                                2, "erp", "patch-3", "steward", "маска", null,
                                Map.of("secret", "***")))));
        assertTrue(maskedPatch.getMessage().contains("маской чтения"));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record_version WHERE entity_id = ? AND record_id = ? AND version = 2",
                Integer.class, entityId("patch_entity"), currentRecord.id()));

        transactions.executeWithoutResult(status -> updateRecordService.handlePatch(
                "patch_entity", key, new UpdateRequest(
                        2, "erp", "patch-4", "steward", "новый секрет", null,
                        Map.of("secret", "new-secret"))));
        stored = mapper.readTree(records.findCurrentVersion(records.findByGoldenKey(
                entityId("patch_entity"), key).orElseThrow()).orElseThrow().value());
        assertEquals("new-secret", stored.get("secret").asText());
        assertEquals("Новое имя", stored.get("name").asText());

        Map<String, Object> clearNote = new LinkedHashMap<>();
        clearNote.put("note", null);
        transactions.executeWithoutResult(status -> updateRecordService.handlePatch(
                "patch_entity", key, new UpdateRequest(
                        3, "erp", "patch-5", "steward", "очистить заметку", null,
                        clearNote)));
        stored = mapper.readTree(records.findCurrentVersion(records.findByGoldenKey(
                entityId("patch_entity"), key).orElseThrow()).orElseThrow().value());
        assertFalse(stored.has("note"));
        assertEquals("new-secret", stored.get("secret").asText());

        var putWithMask = assertThrows(ApiException.Unprocessable.class, () ->
                transactions.executeWithoutResult(status -> updateRecordService.handle(
                        "patch_entity", key, new UpdateRequest(
                                4, "erp", "patch-6", "steward", "полный с маской", null,
                                Map.of("name", "Полное", "secret", "***")))));
        assertTrue(putWithMask.getMessage().contains("маской чтения"));

        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "patch_entity", key, new UpdateRequest(
                        4, "erp", "patch-7", "steward", "полная замена", null,
                        Map.of("name", "Полное"))));
        stored = mapper.readTree(records.findCurrentVersion(records.findByGoldenKey(
                entityId("patch_entity"), key).orElseThrow()).orElseThrow().value());
        assertEquals("Полное", stored.get("name").asText());
        assertFalse(stored.has("secret"));
        assertFalse(stored.has("address"));
    }

    private long entityId(String code) {
        return jdbc.queryForObject("SELECT id FROM entity WHERE code = ?", Long.class, code);
    }

    @Test
    void saveDraftKeepsMaskingPolicyFromHttpPayload() throws Exception {
        metamodelService.createEntity("mask_save", "Маска", "flat", "MKS");
        ObjectMapper snake = new ObjectMapper()
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        MetamodelController controller = new MetamodelController(metamodelService, snake);
        var request = snake.readValue("""
                {"attributes":[
                  {"code":"secret","name":"Секрет","data_type":"string","masking_policy":"full"},
                  {"code":"hidden","name":"Скрыто","data_type":"string","masking_policy":"none"}
                ]}
                """, MetamodelController.SaveDraftRequest.class);

        controller.saveDraft("mask_save", request);

        Map<String, String> policies = new java.util.HashMap<>();
        for (var row : jdbc.queryForList("""
                SELECT a.code, a.masking_policy
                FROM attribute a
                JOIN entity_version ev ON ev.id = a.entity_version_id
                JOIN entity e ON e.id = ev.entity_id
                WHERE e.code = 'mask_save'
                """)) {
            policies.put((String) row.get("code"), (String) row.get("masking_policy"));
        }
        assertEquals("full", policies.get("secret"));
        assertEquals("none", policies.get("hidden"));

        // Ответ API тоже должен содержать snake_case-поле политики.
        @SuppressWarnings("unchecked")
        Map<String, Object> draft = (Map<String, Object>) controller.describe("mask_save").get("draft");
        String json = snake.writeValueAsString(draft);
        assertTrue(json.contains("\"masking_policy\":\"full\""));
        assertTrue(json.contains("\"masking_policy\":\"none\""));
    }

    @Test
    void fullCycle() throws Exception {
        // 1. Новая запись -> OK_NEW с golden key
        var created = createRequestService.handle(new CreateRequest(
                "erp", "req-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        assertEquals("OK_NEW", created.result());
        assertEquals("LE-000001", created.golden_key());

        // 2. Повтор того же запроса -> идемпотентно, тот же ключ, без дубля
        var repeated = createRequestService.handle(new CreateRequest(
                "erp", "req-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        assertEquals("OK_NEW", repeated.result());
        assertEquals("LE-000001", repeated.golden_key());

        // 3. Тот же ИНН, другой request_id -> OK_EXISTING (search-before-create)
        var existing = createRequestService.handle(new CreateRequest(
                "crm", "req-2", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "Ромашка (дубль из CRM)")));
        assertEquals("OK_EXISTING", existing.result());
        assertEquals("LE-000001", existing.golden_key());

        // 4. Битый ИНН -> REJECTED, ошибки описаны
        var rejected = createRequestService.handle(new CreateRequest(
                "erp", "req-3", "legal_entity",
                Map.of("inn", "123", "name_full", "Битый")));
        assertEquals("REJECTED", rejected.result());
        assertNotNull(rejected.errors());
        assertTrue(rejected.errors().get(0).contains("regex"));

        // 5. Чтение текущей версии по golden key
        var record = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        var version = records.findCurrentVersion(record).orElseThrow();
        assertTrue(version.value().contains("Ромашка"));
        assertEquals(1, version.version());

        // 6. Outbox: ровно одно событие Created (дубли и реджекты событий не порождают)
        Integer events = jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Created'", Integer.class);
        assertEquals(1, events);
        var envelope = jdbc.queryForMap("SELECT * FROM outbox_event");
        assertEquals("legal_entity", envelope.get("entity_type"));
        assertEquals("LE-000001", envelope.get("entity_key"));
        assertEquals(1, envelope.get("record_version"));
        assertEquals(1, envelope.get("entity_version"));
        assertEquals(1, envelope.get("schema_version"));
        JsonNode createdPayload = assertOutboxSnapshot("Created", 1);
        assertEquals(version.validFrom(), createdPayload.get("valid_from").asText());
        assertTrue(createdPayload.get("valid_to").isNull());

        // 7. Партиции и view сгенерированы
        List<String> partitions = jdbc.queryForList(
                "SELECT tablename FROM pg_tables WHERE schemaname = 'public' AND tablename LIKE '%legal_entity%'",
                String.class);
        assertTrue(partitions.containsAll(List.of(
                "record_legal_entity", "record_version_legal_entity",
                "record_version_archive_legal_entity")));
        List<Map<String, Object>> viewRows = jdbc.queryForList("SELECT * FROM v_legal_entity");
        assertEquals(1, viewRows.size());
        assertEquals("LE-000001", viewRows.get(0).get("golden_key"));

        // 8. Обновление: версия 2, прежняя версия закрыта, current сдвинут
        UpdateRequest updateRequest = new UpdateRequest(
                1, "erp", null, "steward", "уточнение наименования", null,
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка Новая"));
        var updated = transactions.execute(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", updateRequest));
        assertEquals("LE-000001", updated.golden_key());
        assertEquals(2, updated.record_version());
        assertEquals(1, updated.entity_version());

        record = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        version = records.findCurrentVersion(record).orElseThrow();
        assertEquals(2, version.version());
        assertEquals(record.currentVersionId(), version.id());
        assertTrue(version.value().contains("ООО Ромашка Новая"));
        assertEquals(1, version.entityVersionId());

        Boolean intervalsMeet = jdbc.queryForObject(
                """
                SELECT old.valid_to = current.valid_from
                FROM record_version old
                JOIN record_version current
                  ON current.record_id = old.record_id AND current.entity_id = old.entity_id
                WHERE old.record_id = ? AND old.entity_id = 1
                  AND old.version = 1 AND current.version = 2
                """,
                Boolean.class, record.id());
        assertTrue(intervalsMeet);
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record_version WHERE record_id = ? AND entity_id = 1",
                Integer.class, record.id()));

        // 9. Outbox Updated: полный снапшот и данные для трассировки
        var updateEnvelope = jdbc.queryForMap(
                "SELECT * FROM outbox_event WHERE event_type = 'Updated'");
        assertEquals("legal_entity", updateEnvelope.get("entity_type"));
        assertEquals("LE-000001", updateEnvelope.get("entity_key"));
        assertEquals(2, updateEnvelope.get("record_version"));
        assertEquals(1, updateEnvelope.get("entity_version"));
        assertEquals("erp", updateEnvelope.get("source_system"));
        assertTrue(updateEnvelope.get("correlation_id").toString().matches("[0-9a-f-]{36}"));
        assertTrue(updateEnvelope.get("payload").toString().contains("ООО Ромашка Новая"));
        assertTrue(updateEnvelope.get("payload").toString().contains("7707083893"));
        assertEquals("2", jdbc.queryForObject(
                "SELECT payload->>'record_version' FROM outbox_event WHERE event_type = 'Updated'",
                String.class));
        assertEquals("1", jdbc.queryForObject(
                "SELECT payload->>'entity_version' FROM outbox_event WHERE event_type = 'Updated'",
                String.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));
        JsonNode updatePayload = assertOutboxSnapshot("Updated", 2);
        assertEquals(version.validFrom(), updatePayload.get("valid_from").asText());
        assertTrue(updatePayload.get("valid_to").isNull());

        var latestEvents = outboxController.list("legal_entity", 1);
        assertEquals(1, latestEvents.size());
        assertEquals("Updated", latestEvents.get(0).event_type());
        assertEquals(2, latestEvents.get(0).payload().get("record_version").asInt());
        assertTrue(outboxController.list("other_entity", 10).isEmpty());

        // 10. Ретрай с прежним expected_version -> 409, новых версий и событий нет
        var conflict = assertThrows(ApiException.Conflict.class, () ->
                transactions.executeWithoutResult(status -> updateRecordService.handle(
                        "legal_entity", "LE-000001", updateRequest)));
        assertTrue(conflict.getMessage().contains("ожидалась версия 1"));
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record_version WHERE record_id = ? AND entity_id = 1",
                Integer.class, record.id()));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));

        // 11. Деактивация: статус archived, новых версий нет, событие Deactivated
        var deactivated = transactions.execute(status -> deactivationService.handle(
                "legal_entity", "LE-000001",
                new DeactivationService.DeactivateRequest(
                        "erp", null, "steward", "дубль контрагента")));
        assertEquals("LE-000001", deactivated.golden_key());
        assertEquals("archived", deactivated.status());
        assertEquals(2, deactivated.record_version());

        record = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        assertEquals("archived", record.status());
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record_version WHERE record_id = ? AND entity_id = 1",
                Integer.class, record.id()));

        var deactivateEnvelope = jdbc.queryForMap(
                "SELECT * FROM outbox_event WHERE event_type = 'Deactivated'");
        assertEquals("legal_entity", deactivateEnvelope.get("entity_type"));
        assertEquals("LE-000001", deactivateEnvelope.get("entity_key"));
        assertEquals(2, deactivateEnvelope.get("record_version"));
        assertEquals("erp", deactivateEnvelope.get("source_system"));
        assertTrue(deactivateEnvelope.get("correlation_id").toString().matches("[0-9a-f-]{36}"));
        JsonNode deactivatedPayload = assertOutboxSnapshot("Deactivated", 2, "archived");
        assertTrue(deactivatedPayload.get("attributes").toString().contains("ООО Ромашка Новая"));

        // 12. Повторная деактивация — 409, новых событий нет
        var alreadyArchived = assertThrows(ApiException.Conflict.class, () ->
                transactions.executeWithoutResult(status -> deactivationService.handle(
                        "legal_entity", "LE-000001",
                        new DeactivationService.DeactivateRequest(
                                "erp", null, "steward", "повтор"))));
        assertTrue(alreadyArchived.getMessage().contains("archived"));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Deactivated'", Integer.class));
    }

    @Test
    void refTargetsAreValidatedOnCreateAndUpdate() {
        createRequestService.handle(new CreateRequest(
                "erp", "ref-legal-target", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "Цель юрлицо")));
        metamodelService.createEntity("person", "Физическое лицо", "flat", "PE");
        metamodelService.addAttribute("person", new AttributeSpec(
                "full_name", "ФИО", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.publish("person");
        createRequestService.handle(new CreateRequest(
                "erp", "ref-person-target", "person", Map.of("full_name", "Иванов Иван")));
        metamodelService.createEntity("product", "Товар", "flat", "PR");
        metamodelService.addAttribute("product", new AttributeSpec(
                "product_ref", "Владелец", "ref", true, false, false, false, false,
                "[\"legal_entity\",\"person\"]", null, null, null, null));
        metamodelService.addAttribute("product", new AttributeSpec(
                "related_parties", "Связанные стороны", "ref", false, false, false, false, true,
                "[\"legal_entity\",\"person\"]", null, null, null, null));
        metamodelService.publish("product");

        var validPerson = createRequestService.handle(new CreateRequest(
                "erp", "ref-valid-person", "product",
                Map.of("product_ref", "PE-000001", "related_parties", List.of("LE-000001"))));
        assertEquals("OK_NEW", validPerson.result());
        jdbc.update("UPDATE record SET status = 'archived' WHERE entity_id = 1 AND golden_key = 'LE-000001'");
        var validArchivedLegal = createRequestService.handle(new CreateRequest(
                "erp", "ref-valid-legal", "product",
                Map.of("product_ref", "LE-000001", "related_parties", List.of("PE-000001"))));
        assertEquals("OK_NEW", validArchivedLegal.result());

        var wrongPrefix = createRequestService.handle(new CreateRequest(
                "erp", "ref-wrong-prefix", "product", Map.of("product_ref", "XX-000001")));
        assertEquals("REJECTED", wrongPrefix.result());
        assertTrue(wrongPrefix.errors().contains(
                "ссылка 'XX-000001' не соответствует ref_targets атрибута 'product_ref' "
                        + "(разрешены: legal_entity, person)"));

        var existingWrongTarget = createRequestService.handle(new CreateRequest(
                "erp", "ref-existing-wrong-target", "product", Map.of("product_ref", "PR-000001")));
        assertEquals("REJECTED", existingWrongTarget.result());
        assertTrue(existingWrongTarget.errors().get(0).contains("не соответствует ref_targets"));

        var missing = createRequestService.handle(new CreateRequest(
                "erp", "ref-missing", "product", Map.of("product_ref", "PE-999999")));
        assertEquals("REJECTED", missing.result());
        assertTrue(missing.errors().contains(
                "ссылка 'product_ref' указывает на несуществующую запись PE-999999"));

        var missingInArray = createRequestService.handle(new CreateRequest(
                "erp", "ref-missing-array", "product", Map.of(
                        "product_ref", "PE-000001",
                        "related_parties", List.of("LE-000001", "PE-999999"))));
        assertEquals("REJECTED", missingInArray.result());
        assertTrue(missingInArray.errors().contains(
                "ссылка 'related_parties[1]' указывает на несуществующую запись PE-999999"));

        var updateError = assertThrows(ApiException.Unprocessable.class, () ->
                transactions.executeWithoutResult(status -> updateRecordService.handle(
                        "product", "PR-000002", new UpdateRequest(
                                1, "erp", null, "steward", "проверка ссылки", null,
                                Map.of("product_ref", "XX-000001")))));
        assertTrue(updateError.getMessage().contains("не соответствует ref_targets"));
        var product = records.findByGoldenKey(3L, "PR-000002").orElseThrow();
        assertEquals(1, records.findCurrentVersion(product).orElseThrow().version());
    }

    @Test
    void publishingRejectsEmptyOrUnknownRefTargets() {
        metamodelService.createEntity("ref_publish", "Проверка ссылок", "flat", "RP");
        metamodelService.addAttribute("ref_publish", new AttributeSpec(
                "target", "Цель", "ref", true, false, false, false, false,
                "[\"legal_entity\"]", null, null, null, null));
        Long attributeId = jdbc.queryForObject(
                """
                SELECT a.id FROM attribute a
                JOIN entity_version ev ON ev.id = a.entity_version_id
                JOIN entity e ON e.id = ev.entity_id
                WHERE e.code = 'ref_publish' AND ev.status = 'draft'
                """,
                Long.class);

        jdbc.update("UPDATE attribute SET ref_targets = NULL WHERE id = ?", attributeId);
        assertThrows(ApiException.Unprocessable.class, () -> metamodelService.publish("ref_publish"));
        jdbc.update("UPDATE attribute SET ref_targets = '[]'::jsonb WHERE id = ?", attributeId);
        var empty = assertThrows(ApiException.Unprocessable.class,
                () -> metamodelService.publish("ref_publish"));
        assertTrue(empty.getMessage().contains("непустой ref_targets"));
        jdbc.update("UPDATE attribute SET ref_targets = ?::jsonb WHERE id = ?",
                "[\"missing_entity\"]", attributeId);
        var unknown = assertThrows(ApiException.Unprocessable.class,
                () -> metamodelService.publish("ref_publish"));
        assertTrue(unknown.getMessage().contains("несуществующую сущность: missing_entity"));
        assertEquals(0, jdbc.queryForObject(
                """
                SELECT COUNT(*) FROM entity_version ev
                JOIN entity e ON e.id = ev.entity_id
                WHERE e.code = 'ref_publish' AND ev.status = 'published'
                """,
                Integer.class));
    }

    @Test
    void invalidUpdateDoesNotChangeRecord() {
        createRequestService.handle(new CreateRequest(
                "erp", "req-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        var before = records.findByGoldenKey(1L, "LE-000001").orElseThrow();

        assertThrows(ApiException.class, () -> transactions.executeWithoutResult(status ->
                updateRecordService.handle("legal_entity", "LE-000001", new UpdateRequest(
                        1, "erp", null, "steward", "битый ИНН", null,
                        Map.of("inn", "123", "name_full", "ООО Ромашка")))));

        var after = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        assertEquals(before.currentVersionId(), after.currentVersionId());
        assertEquals(1, records.findCurrentVersion(after).orElseThrow().version());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record_version WHERE record_id = ? AND entity_id = 1",
                Integer.class, after.id()));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));
    }

    @Test
    void unknownAttributesAreRejectedOnCreateAndUpdate() {
        var rejected = createRequestService.handle(new CreateRequest(
                "erp", "unknown-create", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка",
                        "legacy_field", "не описано в метамодели")));
        assertEquals("REJECTED", rejected.result());
        assertTrue(rejected.errors().contains("неизвестный атрибут: legacy_field"));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM record", Integer.class));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class));

        createRequestService.handle(new CreateRequest(
                "erp", "known-create", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        var error = assertThrows(ApiException.Unprocessable.class, () ->
                transactions.executeWithoutResult(status -> updateRecordService.handle(
                        "legal_entity", "LE-000001", new UpdateRequest(
                                1, "erp", null, "steward", "проверка схемы", null,
                                Map.of("inn", "7707083893", "name_full", "ООО Ромашка",
                                        "legacy_field", "не описано в метамодели")))));
        assertTrue(error.getMessage().contains("неизвестный атрибут: legacy_field"));
        var record = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        assertEquals(1, records.findCurrentVersion(record).orElseThrow().version());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record_version WHERE record_id = ? AND entity_id = 1",
                Integer.class, record.id()));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));
    }

    @Test
    void futureUpdateClosesIntervalButDoesNotActivateVersion() throws Exception {
        createRequestService.handle(new CreateRequest(
                "erp", "req-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        var before = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        String validFrom = OffsetDateTime.now().plusDays(2).toString();
        UpdateRequest request = new UpdateRequest(
                1, "erp", null, "steward", "плановое изменение", validFrom,
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка Будущая"));

        var updated = transactions.execute(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", request));

        assertEquals(2, updated.record_version());
        assertEquals(1, updated.entity_version());
        var after = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        assertEquals(before.currentVersionId(), after.currentVersionId());
        assertEquals(1, recordController.getCurrent("legal_entity", "LE-000001").get("record_version"));

        Boolean closedAtFutureBoundary = jdbc.queryForObject(
                "SELECT valid_to = ?::timestamptz FROM record_version WHERE id = ? AND entity_id = 1",
                Boolean.class, validFrom, before.currentVersionId());
        assertTrue(closedAtFutureBoundary);

        OffsetDateTime boundary = OffsetDateTime.parse(validFrom);
        var beforeBoundary = records.findVersionAsOf(
                after, boundary.minusDays(1).toString()).orElseThrow();
        var afterBoundary = records.findVersionAsOf(
                after, boundary.plusDays(1).toString()).orElseThrow();
        assertEquals(1, beforeBoundary.version());
        assertEquals(2, afterBoundary.version());
        assertTrue(afterBoundary.value().contains("ООО Ромашка Будущая"));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));

        UpdateRequest urgentRequest = new UpdateRequest(
                1, "erp", null, "steward", "срочное изменение", null,
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка Срочная"));
        var pendingConflict = assertThrows(ApiException.Conflict.class, () ->
                transactions.executeWithoutResult(status -> updateRecordService.handle(
                        "legal_entity", "LE-000001", urgentRequest)));
        assertTrue(pendingConflict.getMessage().contains("дождитесь активации или отмените"));
        assertEquals(before.currentVersionId(), records.findByGoldenKey(1L, "LE-000001")
                .orElseThrow().currentVersionId());

        assertThrows(ApiException.Conflict.class, () -> transactions.executeWithoutResult(status ->
                updateRecordService.handle("legal_entity", "LE-000001", request)));
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record_version WHERE record_id = ? AND entity_id = 1",
                Integer.class, after.id()));
        assertEquals(0, activationService.activateDueVersions());

        String activationTime = OffsetDateTime.now().minusSeconds(1).toString();
        jdbc.update(
                """
                UPDATE record_version SET valid_from = ?::timestamptz
                WHERE record_id = ? AND entity_id = 1 AND version = 2
                """,
                activationTime, after.id());
        jdbc.update(
                """
                UPDATE record_version SET valid_to = ?::timestamptz
                WHERE record_id = ? AND entity_id = 1 AND version = 1
                """,
                activationTime, after.id());

        assertEquals(1, activationService.activateDueVersions());
        assertEquals(2, recordController.getCurrent("legal_entity", "LE-000001").get("record_version"));
        var activationEnvelope = jdbc.queryForMap(
                "SELECT * FROM outbox_event WHERE event_type = 'Updated'");
        assertNotNull(activationEnvelope.get("message_id"));
        assertEquals("legal_entity", activationEnvelope.get("entity_type"));
        assertEquals("LE-000001", activationEnvelope.get("entity_key"));
        assertEquals(2, activationEnvelope.get("record_version"));
        assertEquals(1, activationEnvelope.get("entity_version"));
        assertEquals(1, activationEnvelope.get("schema_version"));
        assertEquals("erp", activationEnvelope.get("source_system"));
        assertTrue(activationEnvelope.get("correlation_id").toString().matches("[0-9a-f-]{36}"));
        assertTrue(activationEnvelope.get("payload").toString().contains("ООО Ромашка Будущая"));
        assertEquals("2", jdbc.queryForObject(
                "SELECT payload->>'record_version' FROM outbox_event WHERE event_type = 'Updated'",
                String.class));
        assertEquals("1", jdbc.queryForObject(
                "SELECT payload->>'entity_version' FROM outbox_event WHERE event_type = 'Updated'",
                String.class));
        JsonNode activationPayload = assertOutboxSnapshot("Updated", 2);
        var activatedRecord = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        var activatedVersion = records.findCurrentVersion(activatedRecord).orElseThrow();
        assertEquals(activatedVersion.validFrom(), activationPayload.get("valid_from").asText());
        assertTrue(activationPayload.get("valid_to").isNull());

        assertEquals(0, activationService.activateDueVersions());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));
    }

    @Test
    void csvImportUsesCreateRequestsAndReportsEveryRow() {
        String csv = """
                inn,name_full
                7707083893,"ООО, Ромашка"
                7707083893,Дубль
                123,Битый
                """;
        MockMultipartFile file = new MockMultipartFile(
                "file", "catalog.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        var report = csvImportService.importCsv(file, "erp", "legal_entity");

        assertEquals(3, report.total());
        assertEquals(2, report.succeeded());
        assertEquals(1, report.rejected());
        assertEquals(0, report.failed());
        assertEquals("OK_NEW", report.rows().get(0).result());
        assertEquals("OK_EXISTING", report.rows().get(1).result());
        assertEquals("REJECTED", report.rows().get(2).result());
        assertTrue(report.rows().get(0).request_id().matches("catalog\\.csv:1:[0-9a-f]{16}"));
        assertTrue(report.rows().get(1).request_id().matches("catalog\\.csv:2:[0-9a-f]{16}"));
        assertTrue(report.rows().get(2).request_id().matches("catalog\\.csv:3:[0-9a-f]{16}"));
        assertEquals(0, report.pending());
        assertEquals(report.rows().get(0).golden_key(), report.rows().get(1).golden_key());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM record", Integer.class));
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM create_request_log", Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Created'", Integer.class));
        var record = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        assertTrue(records.findCurrentVersion(record).orElseThrow().value().contains("ООО, Ромашка"));

        var repeated = csvImportService.importCsv(file, "erp", "legal_entity");
        assertEquals(2, repeated.succeeded());
        assertEquals(1, repeated.rejected());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM record", Integer.class));
        assertEquals(3, jdbc.queryForObject("SELECT COUNT(*) FROM create_request_log", Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Created'", Integer.class));

        String fixedCsv = """
                inn,name_full
                7707083893,"ООО, Ромашка"
                7707083893,Дубль
                7707083894,Исправленный
                """;
        MockMultipartFile fixedFile = new MockMultipartFile(
                "file", "catalog.csv", "text/csv", fixedCsv.getBytes(StandardCharsets.UTF_8));
        var fixed = csvImportService.importCsv(fixedFile, "erp", "legal_entity");
        assertEquals(3, fixed.succeeded());
        assertEquals(0, fixed.rejected());
        assertEquals("OK_NEW", fixed.rows().get(2).result());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM record", Integer.class));
        assertEquals(4, jdbc.queryForObject("SELECT COUNT(*) FROM create_request_log", Integer.class));
    }

    @Test
    void csvImportCountsPendingRowsWithoutBlockingOthers() {
        createRequestService.handle(new CreateRequest(
                "erp", "csv-pending-seed", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        transactions.executeWithoutResult(status -> deactivationService.handle(
                "legal_entity", "LE-000001",
                new DeactivationService.DeactivateRequest("erp", "csv-pending-deactivate",
                        "steward", "дубль контрагента")));

        String csv = """
                inn,name_full
                7707083894,Новая организация
                7707083893,Архивная организация
                """;
        MockMultipartFile file = new MockMultipartFile(
                "file", "pending.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        var report = csvImportService.importCsv(file, "erp", "legal_entity");
        assertEquals(2, report.total());
        assertEquals(1, report.succeeded());
        assertEquals(1, report.pending());
        assertEquals(0, report.rejected());
        assertEquals(0, report.failed());
        assertEquals("OK_NEW", report.rows().get(0).result());
        assertEquals("PENDING", report.rows().get(1).result());
        assertTrue(report.rows().get(1).errors().get(0).contains("архивной записи LE-000001"));
        assertTrue(records.findByGoldenKey(1L, "LE-000002").isPresent());
        assertEquals(1, pendingRequests.list("pending", 100).size());

        var repeated = csvImportService.importCsv(file, "erp", "legal_entity");
        assertEquals(1, repeated.succeeded());
        assertEquals(1, repeated.pending());
        assertEquals(1, pendingRequests.list("pending", 100).size());

        transactions.executeWithoutResult(status -> stewardService.reactivate(
                pendingRequests.list("pending", 100).get(0).id(),
                "steward", "подтверждено обращение"));
        var afterDecision = csvImportService.importCsv(file, "erp", "legal_entity");
        assertEquals(2, afterDecision.succeeded());
        assertEquals(0, afterDecision.pending());
        assertEquals("OK_EXISTING", afterDecision.rows().get(1).result());
    }

    @Test
    void csvImportIsolatesRowFailureWithinChunk() {
        long entityId = metamodelService.createEntity(
                "batch_unique", "Пакетная уникальность", "flat", "BU");
        metamodelService.addAttribute("batch_unique", new AttributeSpec(
                "code", "Код", "string", true, false, true, false, false,
                null, null, null, null, null));
        metamodelService.publish("batch_unique");
        createRequestService.handle(new CreateRequest(
                "erp", "batch-seed", "batch_unique", Map.of("code", "X")));

        jdbc.execute("""
                CREATE FUNCTION fail_batch_bad() RETURNS trigger AS $$
                BEGIN
                  IF NEW.value->>'code' = 'BAD' THEN
                    RAISE EXCEPTION 'batch row failure';
                  END IF;
                  RETURN NEW;
                END;
                $$ LANGUAGE plpgsql
                """);
        jdbc.execute("""
                CREATE TRIGGER fail_batch_bad_trigger
                BEFORE INSERT ON record_version
                FOR EACH ROW EXECUTE FUNCTION fail_batch_bad()
                """);

        String csv = """
                code
                Y
                X
                BAD
                Z
                """;
        MockMultipartFile file = new MockMultipartFile(
                "file", "batch.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        var report = csvImportService.importCsv(file, "erp", "batch_unique");
        assertEquals(4, report.total());
        assertEquals(3, report.succeeded());
        assertEquals(0, report.pending());
        assertEquals(0, report.rejected());
        assertEquals(1, report.failed());
        assertEquals("OK_NEW", report.rows().get(0).result());
        assertEquals("OK_EXISTING", report.rows().get(1).result());
        assertEquals("BU-000001", report.rows().get(1).golden_key());
        assertEquals("ERROR", report.rows().get(2).result());
        assertTrue(report.rows().get(2).errors().get(0).contains("строка откачена"));
        assertTrue(report.rows().get(2).errors().get(0).contains("batch row failure"));
        assertEquals("OK_NEW", report.rows().get(3).result());
        assertEquals(List.of("X", "Y", "Z"), jdbc.queryForList(
                """
                SELECT current.value->>'code'
                FROM record r
                JOIN record_version current
                  ON current.id = r.current_version_id AND current.entity_id = r.entity_id
                WHERE r.entity_id = ?
                ORDER BY r.id
                """,
                String.class, entityId));
        assertEquals(3, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record WHERE entity_id = ?", Integer.class, entityId));
    }

    @Test
    void csvImportParsesMultipleAttributesFromJsonArrays() throws Exception {
        metamodelService.createEntity("multi_csv", "Множественные атрибуты", "flat", "MC");
        metamodelService.addAttribute("multi_csv", new AttributeSpec(
                "name", "Имя", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("multi_csv", new AttributeSpec(
                "tags", "Теги", "string", false, false, false, false, true,
                null, null, null, null, null));
        metamodelService.addAttribute("multi_csv", new AttributeSpec(
                "amounts", "Суммы", "decimal", false, false, false, false, true,
                null, null, null, null, null));
        metamodelService.addAttribute("multi_csv", new AttributeSpec(
                "dates", "Даты", "date", false, false, false, false, true,
                null, null, null, null, null));
        metamodelService.addAttribute("multi_csv", new AttributeSpec(
                "kinds", "Типы", "enum", false, false, false, false, true,
                null, "[\"a\",\"b\"]", null, null, null));
        metamodelService.publish("multi_csv");

        String csv = """
                name,tags,amounts,dates,kinds
                Row,"[""x"",""y""]","[1.5,2.5]","[""2026-01-01"",""2026-02-01""]","[""a"",""b""]"
                Broken,x|y,1.5,2026-01-01,a
                """;
        MockMultipartFile file = new MockMultipartFile(
                "file", "multi.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        var report = csvImportService.importCsv(file, "erp", "multi_csv");

        assertEquals(2, report.total());
        assertEquals(1, report.succeeded());
        assertEquals(1, report.rejected());
        assertEquals("OK_NEW", report.rows().get(0).result());
        assertEquals("REJECTED", report.rows().get(1).result());
        assertTrue(report.rows().get(1).errors().contains(
                "атрибут tags: значение должно быть JSON-массивом"));

        Long entityId = jdbc.queryForObject("SELECT id FROM entity WHERE code = 'multi_csv'", Long.class);
        var record = records.findByGoldenKey(entityId, "MC-000001").orElseThrow();
        JsonNode stored = mapper.readTree(records.findCurrentVersion(record).orElseThrow().value());
        assertEquals(2, stored.get("tags").size());
        assertEquals("y", stored.get("tags").get(1).asText());
        assertEquals(2, stored.get("amounts").size());
        assertEquals("2026-02-01", stored.get("dates").get(1).asText());
        assertEquals("b", stored.get("kinds").get(1).asText());
    }

    @Test
    void csvUpdateMergesColumnsAndIsIdempotent() throws Exception {
        createRequestService.handle(new CreateRequest(
                "erp", "seed-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        createRequestService.handle(new CreateRequest(
                "erp", "seed-2", "legal_entity",
                Map.of("inn", "7801000005", "name_full", "АО Северный ветер")));

        String csv = """
                golden_key,inn,name_full
                LE-000001,7707083893,ООО Ромашка Новая
                LE-000002,7801000005,АО Северный ветер Новый
                LE-999999,7707083893,Нет такой записи
                """;
        MockMultipartFile file = new MockMultipartFile(
                "file", "updates.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        var report = csvUpdateService.importCsv(
                file, "erp", "legal_entity", "steward", "массовая правка наименований");

        assertEquals(3, report.total());
        assertEquals(2, report.succeeded());
        assertEquals(1, report.rejected());
        assertEquals(0, report.failed());
        assertEquals("OK_UPDATED", report.rows().get(0).result());
        assertEquals(2, report.rows().get(0).record_version());
        assertEquals("REJECTED", report.rows().get(2).result());

        var first = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        JsonNode merged = mapper.readTree(records.findCurrentVersion(first).orElseThrow().value());
        assertEquals(2, records.findCurrentVersion(first).orElseThrow().version());
        assertEquals("ООО Ромашка Новая", merged.get("name_full").asText());
        assertEquals("7707083893", merged.get("inn").asText());
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));

        var repeated = csvUpdateService.importCsv(
                file, "erp", "legal_entity", "steward", "массовая правка наименований");
        assertEquals("OK_EXISTING", repeated.rows().get(0).result());
        assertEquals(2, repeated.succeeded());
        assertEquals(1, repeated.rejected());
        assertEquals(2, records.findCurrentVersion(
                records.findByGoldenKey(1L, "LE-000001").orElseThrow()).orElseThrow().version());
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));
        assertEquals(3, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record_change_request_log", Integer.class));
    }

    @Test
    void csvUpdateIsFullSnapshotWithRequiredHeader() throws Exception {
        metamodelService.createEntity("csv_full_update", "Полное CSV-обновление", "flat", "CF");
        metamodelService.addAttribute("csv_full_update", new AttributeSpec(
                "code", "Код", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("csv_full_update", new AttributeSpec(
                "note", "Заметка", "string", false, false, false, false, false,
                null, null, null, null, null));
        metamodelService.publish("csv_full_update");
        createRequestService.handle(new CreateRequest(
                "erp", "cf-seed", "csv_full_update", Map.of("code", "C1", "note", "Было")));

        MockMultipartFile clearNote = new MockMultipartFile(
                "file", "full-clear.csv", "text/csv", """
                        golden_key,code,note
                        CF-000001,C1,
                        """.getBytes(StandardCharsets.UTF_8));
        var cleared = csvUpdateService.importCsv(
                clearNote, "erp", "csv_full_update", "steward", "очистка заметки");
        assertEquals(1, cleared.succeeded());
        var record = records.findByGoldenKey(
                jdbc.queryForObject("SELECT id FROM entity WHERE code = 'csv_full_update'", Long.class),
                "CF-000001").orElseThrow();
        JsonNode value = mapper.readTree(records.findCurrentVersion(record).orElseThrow().value());
        assertEquals(2, records.findCurrentVersion(record).orElseThrow().version());
        assertEquals("C1", value.get("code").asText());
        assertFalse(value.has("note"));

        MockMultipartFile missingRequired = new MockMultipartFile(
                "file", "full-missing-required.csv", "text/csv", """
                        golden_key,code,note
                        CF-000001,,
                        """.getBytes(StandardCharsets.UTF_8));
        var rejected = csvUpdateService.importCsv(
                missingRequired, "erp", "csv_full_update", "steward", "пустой обязательный");
        assertEquals(1, rejected.rejected());
        assertEquals("REJECTED", rejected.rows().get(0).result());
        assertEquals(2, records.findCurrentVersion(record).orElseThrow().version());

        MockMultipartFile missingColumn = new MockMultipartFile(
                "file", "full-missing-column.csv", "text/csv", """
                        golden_key,code
                        CF-000001,C1
                        """.getBytes(StandardCharsets.UTF_8));
        var missingError = assertThrows(ApiException.class, () -> csvUpdateService.importCsv(
                missingColumn, "erp", "csv_full_update", "steward", "нет колонки note"));
        assertTrue(missingError.getMessage().contains("не хватает колонок атрибутов: note"));

        MockMultipartFile unknownColumn = new MockMultipartFile(
                "file", "full-unknown-column.csv", "text/csv", """
                        golden_key,code,note,extra
                        CF-000001,C1,,
                        """.getBytes(StandardCharsets.UTF_8));
        var unknownError = assertThrows(ApiException.class, () -> csvUpdateService.importCsv(
                unknownColumn, "erp", "csv_full_update", "steward", "лишняя колонка"));
        assertTrue(unknownError.getMessage().contains("неизвестные колонки в заголовке CSV: extra"));
        assertEquals(2, records.findCurrentVersion(record).orElseThrow().version());
    }

    @Test
    void csvDeactivationArchivesAndIsIdempotent() {
        createRequestService.handle(new CreateRequest(
                "erp", "seed-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        createRequestService.handle(new CreateRequest(
                "erp", "seed-2", "legal_entity",
                Map.of("inn", "7801000005", "name_full", "АО Северный ветер")));

        String csv = """
                golden_key
                LE-000001
                LE-000002
                LE-999999
                """;
        MockMultipartFile file = new MockMultipartFile(
                "file", "deactivations.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));

        var report = csvDeactivationService.importCsv(
                file, "erp", "legal_entity", "steward", "закрытие контрагентов");

        assertEquals(3, report.total());
        assertEquals(2, report.succeeded());
        assertEquals(1, report.rejected());
        assertEquals(0, report.failed());
        assertEquals("OK_ARCHIVED", report.rows().get(0).result());
        assertEquals("REJECTED", report.rows().get(2).result());
        assertEquals("archived", records.findByGoldenKey(1L, "LE-000001").orElseThrow().status());
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Deactivated'", Integer.class));
        assertEquals(1, records.findCurrentVersion(
                records.findByGoldenKey(1L, "LE-000001").orElseThrow()).orElseThrow().version());

        var repeated = csvDeactivationService.importCsv(
                file, "erp", "legal_entity", "steward", "закрытие контрагентов");
        assertEquals("OK_EXISTING", repeated.rows().get(0).result());
        assertEquals(2, repeated.succeeded());
        assertEquals(1, repeated.rejected());
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Deactivated'", Integer.class));
        assertEquals(3, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record_change_request_log", Integer.class));
    }

    @Test
    void exportsCurrentRecordsAndVersionsAsCsv() {
        createRequestService.handle(new CreateRequest(
                "erp", "seed-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        createRequestService.handle(new CreateRequest(
                "erp", "seed-2", "legal_entity",
                Map.of("inn", "7801000005", "name_full", "АО Северный ветер")));
        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "legal_entity", "LE-000001",
                new UpdateRequest(1, "erp", null, "steward", "уточнение", null,
                        Map.of("inn", "7707083893", "name_full", "ООО Ромашка Новая"))));

        var current = recordExportService.export("legal_entity",
                new RecordExportService.ExportRequest(null, null, "current"));
        String currentCsv = new String(current.content(), StandardCharsets.UTF_8)
                .replace("\uFEFF", "");
        String[] currentLines = currentCsv.split("\n");
        assertEquals(3, currentLines.length);
        assertTrue(current.filename().matches("legal_entity_current_\\d{8}_\\d{6}\\.csv"));
        assertEquals("golden_key,record_status,record_version,entity_version,valid_from,inn,name_full",
                currentLines[0]);
        assertTrue(currentLines[1].startsWith("LE-000001,active,2,"));
        assertTrue(currentLines[2].startsWith("LE-000002,active,1,"));
        assertEquals(2, current.rows());

        var versions = recordExportService.export("legal_entity",
                new RecordExportService.ExportRequest(null, null, "versions"));
        String versionsCsv = new String(versions.content(), StandardCharsets.UTF_8)
                .replace("\uFEFF", "");
        String[] versionLines = versionsCsv.split("\n");
        assertEquals(4, versionLines.length);
        assertEquals("golden_key,record_status,record_version,entity_version,valid_from,valid_to,"
                + "author,change_reason,created_at,inn,name_full", versionLines[0]);
        assertTrue(versionLines[1].startsWith("LE-000001,active,1,"));
        assertTrue(versionLines[2].startsWith("LE-000001,active,2,"));
        String[] firstVersion = versionLines[1].split(",", -1);
        String[] secondVersion = versionLines[2].split(",", -1);
        OffsetDateTime.parse(firstVersion[4]);
        OffsetDateTime.parse(firstVersion[5]);
        OffsetDateTime.parse(firstVersion[8]);
        OffsetDateTime.parse(secondVersion[4]);
        assertEquals("", secondVersion[5]);
        assertFalse(versionsCsv.contains("infinity"));
        String[] currentFirst = currentLines[1].split(",", -1);
        OffsetDateTime.parse(currentFirst[4]);

        var selected = recordExportService.export("legal_entity",
                new RecordExportService.ExportRequest("active", List.of("LE-000002"), "current"));
        assertEquals(1, selected.rows());
        assertThrows(ApiException.class, () -> recordExportService.export("legal_entity",
                new RecordExportService.ExportRequest(null, List.of("LE-999999"), "current")));
    }

    @Test
    void exportMasksPersonalAttributes() {
        metamodelService.createEntity("export_secret", "Секрет", "flat", "ES");
        metamodelService.addAttribute("export_secret", new AttributeSpec(
                "secret", "Секрет", "string", true, false, false, true, false,
                null, null, null, null, null, "full", null));
        metamodelService.publish("export_secret");
        createRequestService.handle(new CreateRequest(
                "erp", "secret-1", "export_secret", Map.of("secret", "top-secret")));

        var file = recordExportService.export("export_secret",
                new RecordExportService.ExportRequest(null, null, "current"));
        String csv = new String(file.content(), StandardCharsets.UTF_8);
        assertTrue(csv.contains("***"));
        assertFalse(csv.contains("top-secret"));
    }

    @Test
    void dataQualityRulesFindViolationsAndRespectArchiveFlag() {
        metamodelService.createEntity("dq_entity", "DQ-сущность", "flat", "DQ");
        metamodelService.addAttribute("dq_entity", new AttributeSpec(
                "inn", "ИНН", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("dq_entity", new AttributeSpec(
                "name_full", "Наименование", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.addAttribute("dq_entity", new AttributeSpec(
                "status", "Статус", "string", false, false, false, false, false,
                null, null, null, null, null));
        metamodelService.publish("dq_entity");

        createRequestService.handle(new CreateRequest(
                "erp", "dq-1", "dq_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка", "status", "active")));
        createRequestService.handle(new CreateRequest(
                "erp", "dq-2", "dq_entity",
                Map.of("inn", "7801000005", "name_full", "АО Северный ветер", "status", "active")));
        jdbc.update("""
                UPDATE record SET updated_at = now() - interval '10 days'
                WHERE entity_id = (SELECT id FROM entity WHERE code = 'dq_entity')
                  AND golden_key = 'DQ-000001'
                """);

        dataQualityService.createRule(new RuleRequest("dq_inn_12", "ИНН из 12 цифр",
                "dq_entity", "inn", "regex", "error",
                Map.of("pattern", "^\\d{12}$"), null, null));
        dataQualityService.createRule(new RuleRequest("dq_status_unique", "Уникальный статус",
                "dq_entity", "status", "unique", "warning", Map.of(), null, null));
        dataQualityService.createRule(new RuleRequest("dq_fresh", "Свежесть записи",
                "dq_entity", null, "freshness", "warning",
                Map.of("max_days", 1), null, null));

        var run = dataQualityService.run(new RunRequest("dq_entity", false));

        assertEquals("completed", run.status());
        assertEquals(2, run.recordsChecked());
        assertEquals(3, run.rulesChecked());
        assertEquals(4, run.findings());
        assertEquals(2, run.errors());
        var runFindings = dataQualityService.findings(run.id(), 100, null).items();
        assertTrue(runFindings.stream().anyMatch(f -> "dq_inn_12".equals(f.ruleCode())
                && "DQ-000001".equals(f.goldenKey())));
        assertTrue(runFindings.stream().anyMatch(f -> "dq_fresh".equals(f.ruleCode())
                && f.message().contains("порог 1")));
        assertTrue(runFindings.stream().anyMatch(f -> "dq_status_unique".equals(f.ruleCode())
                && f.message().contains("DQ-000001") && f.message().contains("DQ-000002")));

        assertEquals(1, dataQualityService.history("dq_entity", 10).size());
        assertEquals(runFindings.size(),
                dataQualityService.findings(run.id(), 100, null).items().size());

        transactions.executeWithoutResult(status -> deactivationService.handle(
                "dq_entity", "DQ-000002",
                new DeactivationService.DeactivateRequest("erp", null, "steward", "тест")));
        var withoutArchived = dataQualityService.run(new RunRequest("dq_entity", false));
        assertEquals(1, withoutArchived.recordsChecked());
        assertEquals(2, withoutArchived.findings());
        var withArchived = dataQualityService.run(new RunRequest("dq_entity", true));
        assertEquals(2, withArchived.recordsChecked());
    }

    @Test
    void dataQualityUniqueChecksOnlyActiveRecords() {
        metamodelService.createEntity("dq_active_unique", "DQ активная уникальность", "flat", "DU");
        metamodelService.addAttribute("dq_active_unique", new AttributeSpec(
                "code", "Код", "string", false, false, false, false, false,
                null, null, null, null, null));
        metamodelService.publish("dq_active_unique");
        createRequestService.handle(new CreateRequest(
                "erp", "du-1", "dq_active_unique", Map.of("code", "X")));
        createRequestService.handle(new CreateRequest(
                "erp", "du-2", "dq_active_unique", Map.of("code", "X")));
        dataQualityService.createRule(new RuleRequest("du_code_unique", "Уникальный код",
                "dq_active_unique", "code", "unique", "error", Map.of(), null, null));

        var activeRun = dataQualityService.run(new RunRequest("dq_active_unique", false));
        assertEquals(2, activeRun.recordsChecked());
        assertEquals(1, activeRun.findings());
        var finding = dataQualityService.findings(activeRun.id(), 100, null).items().get(0);
        assertEquals("du_code_unique", finding.ruleCode());
        assertTrue(finding.message().contains("DU-000001"));
        assertTrue(finding.message().contains("DU-000002"));

        transactions.executeWithoutResult(status -> deactivationService.handle(
                "dq_active_unique", "DU-000002",
                new DeactivationService.DeactivateRequest("erp", "du-arch-2", "steward", "архив")));
        var withoutArchived = dataQualityService.run(new RunRequest("dq_active_unique", false));
        assertEquals(1, withoutArchived.recordsChecked());
        assertEquals(0, withoutArchived.findings());
        var withArchived = dataQualityService.run(new RunRequest("dq_active_unique", true));
        assertEquals(2, withArchived.recordsChecked());
        assertEquals(0, withArchived.findings());

        transactions.executeWithoutResult(status -> deactivationService.handle(
                "dq_active_unique", "DU-000001",
                new DeactivationService.DeactivateRequest("erp", "du-arch-1", "steward", "архив")));
        var allArchived = dataQualityService.run(new RunRequest("dq_active_unique", true));
        assertEquals(2, allArchived.recordsChecked());
        assertEquals(0, allArchived.findings());
        assertEquals("completed", allArchived.status());
    }

    @Test
    void dataQualityChecksRefTargets() {
        createRequestService.handle(new CreateRequest(
                "erp", "dq-ref-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        metamodelService.createEntity("dq_ref", "Ссылочная запись", "flat", "DR");
        metamodelService.addAttribute("dq_ref", new AttributeSpec(
                "target", "Цель", "ref", true, false, false, false, false,
                "[\"legal_entity\"]", null, null, null, null));
        metamodelService.publish("dq_ref");
        createRequestService.handle(new CreateRequest(
                "erp", "dq-ref-2", "dq_ref", Map.of("target", "LE-000001")));
        dataQualityService.createRule(new RuleRequest("dq_ref_exists", "Цель существует",
                "dq_ref", "target", "ref_exists", "error", Map.of(), null, null));

        assertEquals(0, dataQualityService.run(
                new RunRequest("dq_ref", false)).findings());

        jdbc.update("""
                UPDATE record_version SET value = jsonb_set(value, '{target}', '"LE-999999"')
                WHERE record_id = (SELECT id FROM record WHERE golden_key = 'DR-000001')
                  AND entity_id = (SELECT id FROM entity WHERE code = 'dq_ref')
                """);
        var broken = dataQualityService.run(new RunRequest("dq_ref", false));
        assertEquals(1, broken.findings());
        var brokenFindings = dataQualityService.findings(broken.id(), 100, null).items();
        assertTrue(brokenFindings.get(0).message().contains("LE-999999"));
    }

    @Test
    void dataQualityValidatesRulesAndSupportsArchiving() {
        dataQualityService.createRule(new RuleRequest("le_inn_10", "ИНН из 10 цифр",
                "legal_entity", "inn", "regex", "error",
                Map.of("pattern", "^\\d{10}$"), "проверка", null));
        assertThrows(ApiException.class, () -> dataQualityService.createRule(
                new RuleRequest("le_inn_10", "Дубль", "legal_entity", "inn", "regex",
                        "error", Map.of("pattern", "^\\d{10}$"), null, null)));
        assertThrows(ApiException.class, () -> dataQualityService.createRule(
                new RuleRequest("le_range", "Диапазон", "legal_entity", "inn", "range",
                        "error", Map.of("min", 1), null, null)));
        assertThrows(ApiException.class, () -> dataQualityService.createRule(
                new RuleRequest("le_bad_regex", "Regex", "legal_entity", "inn", "regex",
                        "error", Map.of("pattern", "["), null, null)));
        assertThrows(ApiException.class, () -> dataQualityService.createRule(
                new RuleRequest("le_fresh_attr", "Свежесть", "legal_entity", "inn",
                        "freshness", "error", Map.of("max_days", 1), null, null)));

        var updated = dataQualityService.updateRule("le_inn_10",
                new RuleRequest(null, "ИНН ровно 10", "legal_entity", "inn", "regex",
                        "warning", Map.of("pattern", "^\\d{10}$"), "обновлено", "active"));
        assertEquals("warning", updated.severity());
        assertEquals("обновлено", updated.description());

        dataQualityService.archiveRule("le_inn_10");
        assertEquals("archived", dataQualityService.listRules("legal_entity", null).get(0).status());
        assertTrue(dataQualityService.listRules("legal_entity", "active").isEmpty());
        assertThrows(ApiException.class,
                () -> dataQualityService.run(new RunRequest("legal_entity", false)));
    }

    @Test
    void dataQualityStartupMarksStaleRunningRunsAsFailed() {
        UUID runningId = UUID.randomUUID();
        UUID completedId = UUID.randomUUID();
        UUID failedId = UUID.randomUUID();
        jdbc.update("INSERT INTO dq_run (id, entity_code, status) VALUES (?, null, 'running')",
                runningId);
        jdbc.update("""
                INSERT INTO dq_run (id, entity_code, status, finished_at, findings)
                VALUES (?, null, 'completed', now(), 0)
                """, completedId);
        jdbc.update("""
                INSERT INTO dq_run (id, entity_code, status, finished_at, error_message)
                VALUES (?, null, 'failed', now(), 'была ошибка')
                """, failedId);

        dataQualityService.failInterruptedRunsOnStartup();

        var running = jdbc.queryForMap("SELECT * FROM dq_run WHERE id = ?", runningId);
        assertEquals("failed", running.get("status"));
        assertNotNull(running.get("finished_at"));
        assertTrue(running.get("error_message").toString().contains("перезапуском сервиса"));
        assertEquals("completed", jdbc.queryForObject(
                "SELECT status FROM dq_run WHERE id = ?", String.class, completedId));
        assertEquals("failed", jdbc.queryForObject(
                "SELECT status FROM dq_run WHERE id = ?", String.class, failedId));
        assertEquals("была ошибка", jdbc.queryForObject(
                "SELECT error_message FROM dq_run WHERE id = ?", String.class, failedId));
        assertEquals(0, dataQualityService.findings(runningId, 100, null).items().size());
    }

    @Test
    void dataQualityFailedRunIsPersistedWithoutPartialFindings() {
        createRequestService.handle(new CreateRequest(
                "erp", "dq-fail-1", "legal_entity",
                Map.of("inn", "7707083891", "name_full", "ООО Первая")));
        createRequestService.handle(new CreateRequest(
                "erp", "dq-fail-2", "legal_entity",
                Map.of("inn", "7707083892", "name_full", "ООО Вторая")));
        var limited = new DataQualityService(mapper, new DataQualityRepository(jdbc),
                new MetamodelRepository(jdbc), records, transactions.getTransactionManager(),
                1000, 1);
        limited.createRule(new RuleRequest("le_inn_12", "ИНН из 12 цифр",
                "legal_entity", "inn", "regex", "error",
                Map.of("pattern", "^\\d{12}$"), null, null));

        assertThrows(ApiException.Unprocessable.class, () ->
                limited.run(new RunRequest("legal_entity", false)));

        var history = dataQualityService.history("legal_entity", 10);
        assertEquals(1, history.size());
        assertEquals("failed", history.get(0).status());
        assertTrue(history.get(0).errorMessage().contains("слишком много нарушений"));
        assertEquals(0, history.get(0).findings());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM dq_finding", Integer.class));
        assertTrue(dataQualityService.findings(history.get(0).id(), 100, null).items().isEmpty());
        assertEquals("failed", dataQualityService.getRun(history.get(0).id()).status());
    }

    @Test
    void dataQualityFindingsUseCursorPagination() {
        for (int i = 1; i <= 3; i++) {
            createRequestService.handle(new CreateRequest(
                    "erp", "dq-page-" + i, "legal_entity",
                    Map.of("inn", "770708389" + i, "name_full", "ООО " + i)));
        }
        dataQualityService.createRule(new RuleRequest("le_inn_12", "ИНН из 12 цифр",
                "legal_entity", "inn", "regex", "error",
                Map.of("pattern", "^\\d{12}$"), null, null));

        var run = dataQualityService.run(new RunRequest("legal_entity", false));
        assertEquals(3, run.findings());
        var first = dataQualityService.findings(run.id(), 2, null);
        assertEquals(2, first.items().size());
        assertTrue(first.next_cursor() != null);
        var second = dataQualityService.findings(run.id(), 2, first.next_cursor());
        assertEquals(1, second.items().size());
        assertEquals(null, second.next_cursor());
        assertEquals(3, java.util.stream.Stream.concat(
                first.items().stream(), second.items().stream())
                .map(f -> f.goldenKey()).distinct().count());
    }

    @Test
    void dataQualityRefExistsUsesRecordEntityVersionSchema() {
        createRequestService.handle(new CreateRequest(
                "erp", "dq-ref-target", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Цель")));
        metamodelService.createEntity("dq_other", "Другая цель", "flat", "DO");
        metamodelService.addAttribute("dq_other", new AttributeSpec(
                "name", "Название", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.publish("dq_other");
        createRequestService.handle(new CreateRequest(
                "erp", "dq-other-1", "dq_other", Map.of("name", "Другая")));

        metamodelService.createEntity("dq_ref_v", "Ссылка версии", "flat", "DV");
        metamodelService.addAttribute("dq_ref_v", new AttributeSpec(
                "target", "Цель", "ref", true, false, false, false, false,
                "[\"legal_entity\"]", null, null, null, null));
        metamodelService.publish("dq_ref_v");
        createRequestService.handle(new CreateRequest(
                "erp", "dq-ref-v1", "dq_ref_v", Map.of("target", "LE-000001")));
        dataQualityService.createRule(new RuleRequest("dq_ref_v_exists", "Цель существует",
                "dq_ref_v", "target", "ref_exists", "error", Map.of(), null, null));
        assertEquals(0, dataQualityService.run(
                new RunRequest("dq_ref_v", false)).findings());

        metamodelService.saveDraft("dq_ref_v", List.of(new AttributeSpec(
                "target", "Цель", "ref", true, false, false, false, false,
                "[\"dq_other\"]", null, null, null, null)));
        assertEquals(2, metamodelService.publish("dq_ref_v"));
        createRequestService.handle(new CreateRequest(
                "erp", "dq-ref-v2", "dq_ref_v", Map.of("target", "DO-000001")));

        assertEquals(0, dataQualityService.run(
                new RunRequest("dq_ref_v", false)).findings());
    }

    @Test
    void metamodelPublishCreatesDqRuleReviewTasks() {
        metamodelService.createEntity("dq_diff", "DQ diff", "flat", "DD");
        metamodelService.addAttribute("dq_diff", new AttributeSpec(
                "inn", "ИНН", "string", true, false, false, false, false,
                null, null, null, null, "{\"regex\":\"^\\\\d{10}$\"}"));
        metamodelService.addAttribute("dq_diff", new AttributeSpec(
                "name", "Имя", "string", true, false, false, false, false,
                null, null, null, null, null));
        metamodelService.publish("dq_diff");
        dataQualityService.createRule(new RuleRequest("dq_diff_inn", "ИНН",
                "dq_diff", "inn", "regex", "error",
                Map.of("pattern", "^\\d{10}$"), null, null));
        dataQualityService.createRule(new RuleRequest("dq_diff_name", "Имя",
                "dq_diff", "name", "required", "warning", Map.of(), null, null));

        metamodelService.createDraft("dq_diff");
        metamodelService.saveDraft("dq_diff", List.of(new AttributeSpec(
                "inn", "ИНН", "string", true, false, false, false, false,
                null, null, null, null, "{\"regex\":\"^\\\\d{12}$\"}")));
        var report = metamodelService.publishDetails("dq_diff");
        assertEquals(2, report.publishedVersion());
        assertEquals(2, report.dqTasksCreated());

        var tasks = stewardTaskService.list("open", "dq_rule_review", 100);
        assertEquals(2, tasks.size());
        var innTask = tasks.stream().filter(t -> "dq_diff_inn".equals(t.ruleCode()))
                .findFirst().orElseThrow();
        assertEquals("dq_diff", innTask.entityCode());
        assertEquals("inn", innTask.attributeCode());
        assertEquals("format_changed", innTask.details().get("change").get("change").asText());
        assertTrue(innTask.details().get("change").get("fields").toString().contains("validation"));
        var nameTask = tasks.stream().filter(t -> "dq_diff_name".equals(t.ruleCode()))
                .findFirst().orElseThrow();
        assertEquals("removed", nameTask.details().get("change").get("change").asText());

        var resolved = stewardTaskService.resolve(innTask.id(), "steward", "правило обновлено");
        assertEquals("resolved", resolved.status());
        assertThrows(ApiException.Conflict.class, () ->
                stewardTaskService.resolve(innTask.id(), "steward", "повтор"));
    }

    @Test
    void cancelledFutureVersionAllowsUrgentUpdate() {
        createRequestService.handle(new CreateRequest(
                "erp", "req-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        String validFrom = OffsetDateTime.now().plusDays(2).toString();
        UpdateRequest future = new UpdateRequest(
                1, "erp", null, "steward", "плановое изменение", validFrom,
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка Будущая"));
        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", future));

        transactions.executeWithoutResult(status -> recordController.cancelScheduledVersion(
                "legal_entity", "LE-000001", 2));

        var record = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        assertEquals(1, records.findCurrentVersion(record).orElseThrow().version());
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record_version WHERE record_id = ? AND entity_id = 1",
                Integer.class, record.id()));
        assertEquals("cancelled", recordController.versions("legal_entity", "LE-000001").get(0).status());
        assertTrue(jdbc.queryForObject(
                "SELECT valid_to = 'infinity' FROM record_version WHERE id = ? AND entity_id = 1",
                Boolean.class, record.currentVersionId()));
        assertEquals("cancelled", jdbc.queryForObject(
                "SELECT status FROM record_version WHERE record_id = ? AND entity_id = 1 AND version = 2",
                String.class, record.id()));
        assertNotNull(jdbc.queryForObject(
                "SELECT cancelled_at FROM record_version WHERE record_id = ? AND entity_id = 1 AND version = 2",
                OffsetDateTime.class, record.id()));

        UpdateRequest urgent = new UpdateRequest(
                1, "erp", null, "steward", "срочное изменение", null,
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка Срочная"));
        var updated = transactions.execute(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", urgent));
        assertEquals(3, updated.record_version());
        assertEquals(3, recordController.getCurrent("legal_entity", "LE-000001").get("record_version"));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));
    }

    @Test
    void onlyApprovedVersionsCanBecomeCurrentAndBeReadAsOf() {
        createRequestService.handle(new CreateRequest(
                "erp", "workflow-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        String validFrom = OffsetDateTime.now().plusDays(2).toString();
        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", new UpdateRequest(
                        1, "erp", "workflow-update", "steward", "черновик", validFrom,
                        Map.of("inn", "7707083893", "name_full", "ООО Ромашка Черновик"))));
        jdbc.update(
                """
                UPDATE record_version
                SET workflow_status = 'draft', status = 'new'
                WHERE record_id = (SELECT id FROM record WHERE golden_key = 'LE-000001')
                  AND entity_id = 1 AND version = 2
                """);
        jdbc.update(
                """
                UPDATE record_version
                SET valid_from = now() - interval '1 minute'
                WHERE record_id = (SELECT id FROM record WHERE golden_key = 'LE-000001')
                  AND entity_id = 1 AND version = 2
                """);
        jdbc.update(
                """
                UPDATE record_version
                SET valid_to = now() + interval '1 day'
                WHERE record_id = (SELECT id FROM record WHERE golden_key = 'LE-000001')
                  AND entity_id = 1 AND version = 1
                """);

        assertEquals(0, activationService.activateDueVersions());
        var record = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        assertEquals(1, records.findCurrentVersion(record).orElseThrow().version());
        assertEquals(1, records.findVersionAsOf(record,
                OffsetDateTime.now().plusHours(1).toString()).orElseThrow().version());
        var history = recordController.versions("legal_entity", "LE-000001");
        assertEquals(1, history.size());
        assertEquals(1, history.get(0).record_version());
        assertEquals("approved", history.get(0).workflow_status());
        assertEquals("current", history.get(0).status());
        assertEquals("draft", jdbc.queryForObject(
                "SELECT workflow_status FROM record_version WHERE entity_id = 1 AND version = 2",
                String.class));
        assertThrows(ApiException.Conflict.class, () ->
                transactions.executeWithoutResult(status -> recordController.cancelScheduledVersion(
                        "legal_entity", "LE-000001", 2)));

        jdbc.update(
                """
                UPDATE record_version
                SET workflow_status = 'rejected', status = 'cancelled', cancelled_at = now()
                WHERE record_id = (SELECT id FROM record WHERE golden_key = 'LE-000001')
                  AND entity_id = 1 AND version = 2
                """);
        var historyAfterReject = recordController.versions("legal_entity", "LE-000001");
        assertEquals(1, historyAfterReject.size());
        assertEquals(1, historyAfterReject.get(0).record_version());
        assertEquals("rejected", jdbc.queryForObject(
                "SELECT workflow_status FROM record_version WHERE entity_id = 1 AND version = 2",
                String.class));
    }

    @Test
    void activationQuarantinesBrokenVersionCreatesStewardTaskAndRetriesAfterResolve() throws Exception {
        createRequestService.handle(new CreateRequest(
                "erp", "act-seed-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "Первая")));
        createRequestService.handle(new CreateRequest(
                "erp", "act-seed-2", "legal_entity",
                Map.of("inn", "7801000005", "name_full", "Вторая")));
        String future = OffsetDateTime.now().plusDays(1).toString();
        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", new UpdateRequest(
                        1, "erp", "act-future-1", "steward", "плановая 1", future,
                        Map.of("inn", "7707083893", "name_full", "Первая будущая"))));
        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "legal_entity", "LE-000002", new UpdateRequest(
                        1, "erp", "act-future-2", "steward", "плановая 2", future,
                        Map.of("inn", "7801000005", "name_full", "Вторая будущая"))));
        Long firstRecordId = jdbc.queryForObject(
                "SELECT id FROM record WHERE entity_id = 1 AND golden_key = 'LE-000001'",
                Long.class);
        Long secondRecordId = jdbc.queryForObject(
                "SELECT id FROM record WHERE entity_id = 1 AND golden_key = 'LE-000002'",
                Long.class);
        jdbc.update("""
                UPDATE record_version
                SET valid_from = now() - interval '1 minute'
                WHERE entity_id = 1 AND version = 2 AND record_id IN (?, ?)
                """, firstRecordId, secondRecordId);
        // Имитируем повреждённый снапшот planned-версии первой записи.
        jdbc.update("""
                UPDATE record_version
                SET value = '[]'::jsonb
                WHERE entity_id = 1 AND record_id = ? AND version = 2
                """, firstRecordId);

        assertEquals(1, activationService.activateDueVersions());

        var first = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        var second = records.findByGoldenKey(1L, "LE-000002").orElseThrow();
        assertEquals(1, records.findCurrentVersion(first).orElseThrow().version());
        assertEquals(2, records.findCurrentVersion(second).orElseThrow().version());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));
        assertTrue(jdbc.queryForObject(
                "SELECT payload::text FROM outbox_event WHERE event_type = 'Updated'",
                String.class).contains("Вторая будущая"));

        Map<String, Object> failure = jdbc.queryForMap(
                "SELECT * FROM record_version_activation_log");
        assertTrue(failure.get("error_message").toString().contains("битый jsonb"));
        assertNull(failure.get("resolved_at"));
        UUID taskId = jdbc.queryForObject(
                "SELECT task_id FROM record_version_activation_log", UUID.class);
        assertNotNull(taskId);
        Map<String, Object> task = jdbc.queryForMap(
                "SELECT * FROM steward_task WHERE id = ?", taskId);
        assertEquals("record_activation_failed", task.get("task_type"));
        assertEquals("legal_entity", task.get("entity_code"));
        assertEquals("open", task.get("status"));
        JsonNode details = mapper.readTree(task.get("details").toString());
        assertEquals("LE-000001", details.get("golden_key").asText());
        assertEquals(2, details.get("record_version").asInt());
        assertTrue(details.get("error_message").asText().contains("битый jsonb"));
        assertEquals(1, stewardTaskService.list(
                "open", "record_activation_failed", 10).size());

        // Отмеченная версия исключена из выборки, дубли задач и лога не создаются.
        assertEquals(0, activationService.activateDueVersions());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record_version_activation_log", Integer.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM steward_task WHERE task_type = 'record_activation_failed'",
                Integer.class));
        assertEquals(1, records.findCurrentVersion(
                records.findByGoldenKey(1L, "LE-000001").orElseThrow()).orElseThrow().version());

        // Исправляем данные и решаем задачу: маркер снимается, следующий тик активирует версию.
        jdbc.update("""
                UPDATE record_version
                SET value = ?::jsonb
                WHERE entity_id = 1 AND record_id = ? AND version = 2
                """, "{\"inn\":\"7707083893\",\"name_full\":\"Первая исправленная\"}",
                firstRecordId);
        var resolvedTask = transactions.execute(status ->
                stewardTaskService.resolve(taskId, "steward", "данные исправлены"));
        assertEquals("resolved", resolvedTask.status());
        assertNotNull(jdbc.queryForObject(
                "SELECT resolved_at FROM record_version_activation_log WHERE task_id = ?",
                OffsetDateTime.class, taskId));
        assertEquals(1, activationService.activateDueVersions());
        first = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        assertTrue(records.findCurrentVersion(first).orElseThrow().value()
                .contains("Первая исправленная"));
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));
    }

    @Test
    void updateRejectsConflictingMatchOrUniqueValueBeforeFutureActivation() {
        createRequestService.handle(new CreateRequest(
                "erp", "unique-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        createRequestService.handle(new CreateRequest(
                "erp", "unique-2", "legal_entity",
                Map.of("inn", "7801000005", "name_full", "АО Северный ветер")));
        String validFrom = OffsetDateTime.now().plusDays(2).toString();
        var conflict = assertThrows(ApiException.Conflict.class, () ->
                transactions.executeWithoutResult(status -> updateRecordService.handle(
                        "legal_entity", "LE-000002", new UpdateRequest(
                                1, "erp", null, "steward", "занятый ИНН", validFrom,
                                Map.of("inn", "7707083893", "name_full", "АО Северный ветер")))));
        assertTrue(conflict.getMessage().contains("уже используется записью LE-000001"));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record_version WHERE record_id = (SELECT id FROM record WHERE golden_key = 'LE-000002') AND version > 1",
                Integer.class));
    }

    @Test
    void plannedVersionReservesKeyFromOtherRecords() {
        createRequestService.handle(new CreateRequest(
                "erp", "reserve-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        createRequestService.handle(new CreateRequest(
                "erp", "reserve-2", "legal_entity",
                Map.of("inn", "7801000005", "name_full", "АО Северный ветер")));
        String reservedInn = "7801000099";
        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", new UpdateRequest(
                        1, "erp", null, "steward", "план нового ИНН",
                        OffsetDateTime.now().plusDays(2).toString(),
                        Map.of("inn", reservedInn, "name_full", "ООО Ромашка План"))));

        CreateRequest pendingRequest = new CreateRequest(
                "erp", "reserve-3", "legal_entity",
                Map.of("inn", reservedInn, "name_full", "Новая организация"));
        var pending = createRequestService.handle(pendingRequest);
        assertEquals("PENDING", pending.result());
        assertNull(pending.golden_key());
        assertTrue(pending.errors().get(0).contains("planned-версией записи LE-000001"));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM record", Integer.class));
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT result FROM create_request_log WHERE request_id = 'reserve-3'",
                String.class));
        var queued = pendingRequests.list("pending", 100);
        assertEquals(1, queued.size());
        assertEquals("LE-000001", queued.get(0).matchedGoldenKey());
        assertEquals("inn", queued.get(0).matchedAttributeCode());
        assertEquals("planned_key", queued.get(0).conflictType());
        assertEquals("PENDING", createRequestService.handle(pendingRequest).result());
        assertEquals(1, pendingRequests.list("pending", 100).size());

        var wrongReactivate = assertThrows(ApiException.Conflict.class, () ->
                transactions.executeWithoutResult(status -> stewardService.reactivate(
                        queued.get(0).id(), "steward", "не тот тип заявки")));
        assertTrue(wrongReactivate.getMessage().contains("planned-версии"));

        var updateConflict = assertThrows(ApiException.Conflict.class, () ->
                transactions.executeWithoutResult(status -> updateRecordService.handle(
                        "legal_entity", "LE-000002", new UpdateRequest(
                                1, "erp", null, "steward", "занятый будущий ИНН", null,
                                Map.of("inn", reservedInn, "name_full", "АО Северный ветер")))));
        assertTrue(updateConflict.getMessage().contains("«ИНН» (inn)"));
        assertTrue(updateConflict.getMessage().contains("зарезервировано записью LE-000001"));
    }

    @Test
    void activationOutboxFailureIsQuarantinedAndDoesNotBlockOthers() throws Exception {
        createRequestService.handle(new CreateRequest(
                "erp", "act-outbox-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "Первая")));
        createRequestService.handle(new CreateRequest(
                "erp", "act-outbox-2", "legal_entity",
                Map.of("inn", "7801000005", "name_full", "Вторая")));
        String future = OffsetDateTime.now().plusDays(1).toString();
        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", new UpdateRequest(
                        1, "erp", "act-outbox-plan-1", "steward", "плановая 1", future,
                        Map.of("inn", "7707083893", "name_full", "Первая будущая"))));
        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "legal_entity", "LE-000002", new UpdateRequest(
                        1, "erp", "act-outbox-plan-2", "steward", "плановая 2", future,
                        Map.of("inn", "7801000005", "name_full", "Вторая будущая"))));
        jdbc.update("""
                UPDATE record_version
                SET valid_from = now() - interval '1 minute'
                WHERE entity_id = 1 AND version = 2
                """);
        jdbc.execute("""
                CREATE FUNCTION fail_outbox_le1() RETURNS trigger AS $$
                BEGIN
                  IF NEW.entity_key = 'LE-000001' THEN
                    RAISE EXCEPTION 'outbox fail for %', NEW.entity_key;
                  END IF;
                  RETURN NEW;
                END;
                $$ LANGUAGE plpgsql
                """);
        jdbc.execute("""
                CREATE TRIGGER fail_outbox_le1_trigger
                BEFORE INSERT ON outbox_event
                FOR EACH ROW EXECUTE FUNCTION fail_outbox_le1()
                """);

        assertEquals(1, activationService.activateDueVersions());

        var first = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        var second = records.findByGoldenKey(1L, "LE-000002").orElseThrow();
        assertEquals(1, records.findCurrentVersion(first).orElseThrow().version());
        assertEquals(2, records.findCurrentVersion(second).orElseThrow().version());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));
        assertTrue(jdbc.queryForObject(
                "SELECT payload::text FROM outbox_event WHERE event_type = 'Updated'",
                String.class).contains("Вторая будущая"));

        Map<String, Object> failure = jdbc.queryForMap(
                "SELECT * FROM record_version_activation_log");
        assertTrue(failure.get("error_message").toString().contains("outbox fail"));
        assertNull(failure.get("resolved_at"));
        UUID taskId = jdbc.queryForObject(
                "SELECT task_id FROM record_version_activation_log", UUID.class);
        assertNotNull(taskId);
        assertEquals("record_activation_failed", jdbc.queryForObject(
                "SELECT task_type FROM steward_task WHERE id = ?", String.class, taskId));
        assertEquals("open", jdbc.queryForObject(
                "SELECT status FROM steward_task WHERE id = ?", String.class, taskId));
        assertEquals(0, activationService.activateDueVersions());
    }

    @Test
    void stewardCancelPlannedResolvesAlreadyActiveBeforeCancellingPlanned() {
        createRequestService.handle(new CreateRequest(
                "erp", "already-cur-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        String reservedInn = "7801000099";
        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", new UpdateRequest(
                        1, "erp", null, "steward", "план нового ИНН",
                        OffsetDateTime.now().plusDays(2).toString(),
                        Map.of("inn", reservedInn, "name_full", "ООО Ромашка План"))));
        assertEquals("PENDING", createRequestService.handle(new CreateRequest(
                "erp", "already-cur-2", "legal_entity",
                Map.of("inn", reservedInn, "name_full", "Новая организация"))).result());
        var queued = pendingRequests.list("pending", 100).get(0);
        Long recordId = jdbc.queryForObject(
                "SELECT id FROM record WHERE entity_id = 1 AND golden_key = 'LE-000001'",
                Long.class);
        // Имитируем, что текущая версия уже получила запрошенное значение.
        jdbc.update("""
                UPDATE record_version
                SET value = value || jsonb_build_object('inn', ?)
                WHERE entity_id = 1 AND record_id = ? AND status = 'current'
                """, reservedInn, recordId);

        var resolved = transactions.execute(status -> stewardService.cancelPlannedAcceptCreate(
                queued.id(), "steward", "текущая уже совпадает"));
        assertEquals("resolved", resolved.status());
        assertEquals("already_active", resolved.resolution());
        assertEquals("LE-000001", resolved.resultGoldenKey());
        assertEquals("planned", records.findVersion(1L, recordId, 2)
                .orElseThrow().status());
        assertNull(records.findVersion(1L, recordId, 2).orElseThrow().cancelledAt());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM record", Integer.class));
        assertEquals("OK_EXISTING", jdbc.queryForObject(
                "SELECT result FROM create_request_log WHERE request_id = 'already-cur-2'",
                String.class));
    }

    @Test
    void stewardCancelsPlannedVersionAndCreatesRecord() throws Exception {
        createRequestService.handle(new CreateRequest(
                "erp", "cancel-planned-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        String reservedInn = "7801000099";
        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", new UpdateRequest(
                        1, "erp", null, "steward", "план нового ИНН",
                        OffsetDateTime.now().plusDays(2).toString(),
                        Map.of("inn", reservedInn, "name_full", "ООО Ромашка План"))));
        var pending = createRequestService.handle(new CreateRequest(
                "erp", "cancel-planned-2", "legal_entity",
                Map.of("inn", reservedInn, "name_full", "Новая организация")));
        assertEquals("PENDING", pending.result());
        var queued = pendingRequests.list("pending", 100).get(0);
        assertEquals("planned_key", queued.conflictType());

        var resolved = transactions.execute(status -> stewardService.cancelPlannedAcceptCreate(
                queued.id(), "steward", "отменяем planned-версию"));
        assertEquals("resolved", resolved.status());
        assertEquals("planned_cancelled", resolved.resolution());
        assertEquals("LE-000002", resolved.resultGoldenKey());

        var original = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        assertEquals(1, records.findCurrentVersion(original).orElseThrow().version());
        assertNull(records.findCurrentVersion(original).orElseThrow().validTo());
        var planned = records.findVersion(1L, original.id(), 2).orElseThrow();
        assertEquals("cancelled", planned.status());
        assertNotNull(planned.cancelledAt());

        var created = records.findByGoldenKey(1L, "LE-000002").orElseThrow();
        assertEquals("active", created.status());
        assertEquals(reservedInn, mapper.readTree(
                records.findCurrentVersion(created).orElseThrow().value()).get("inn").asText());
        assertEquals("OK_NEW", jdbc.queryForObject(
                "SELECT result FROM create_request_log WHERE request_id = 'cancel-planned-2'",
                String.class));
        assertEquals("LE-000002", jdbc.queryForObject(
                "SELECT golden_key FROM create_request_log WHERE request_id = 'cancel-planned-2'",
                String.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Created' "
                        + "AND entity_key = 'LE-000002'", Integer.class));

        var retry = createRequestService.handle(new CreateRequest(
                "erp", "cancel-planned-2", "legal_entity",
                Map.of("inn", reservedInn, "name_full", "Новая организация")));
        assertEquals("OK_NEW", retry.result());
        assertEquals("LE-000002", retry.golden_key());
    }

    @Test
    void stewardRejectsPlannedKeyAndLeavesPlannedVersion() {
        createRequestService.handle(new CreateRequest(
                "erp", "reject-planned-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        String reservedInn = "7801000099";
        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", new UpdateRequest(
                        1, "erp", null, "steward", "план нового ИНН",
                        OffsetDateTime.now().plusDays(2).toString(),
                        Map.of("inn", reservedInn, "name_full", "ООО Ромашка План"))));
        assertEquals("PENDING", createRequestService.handle(new CreateRequest(
                "erp", "reject-planned-2", "legal_entity",
                Map.of("inn", reservedInn, "name_full", "Новая организация"))).result());
        var queued = pendingRequests.list("pending", 100).get(0);
        var rejected = transactions.execute(status ->
                stewardService.reject(queued.id(), "steward", "дубль не нужен"));
        assertEquals("rejected", rejected.status());
        assertEquals("rejected", rejected.resolution());
        assertEquals("REJECTED", jdbc.queryForObject(
                "SELECT result FROM create_request_log WHERE request_id = 'reject-planned-2'",
                String.class));
        var original = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        assertEquals("planned", records.findVersion(1L, original.id(), 2)
                .orElseThrow().status());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM record", Integer.class));
    }

    @Test
    void stewardCancelPlannedResolvesAsExistingWhenVersionAlreadyActive() throws Exception {
        createRequestService.handle(new CreateRequest(
                "erp", "active-planned-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        String reservedInn = "7801000099";
        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", new UpdateRequest(
                        1, "erp", null, "steward", "план нового ИНН",
                        OffsetDateTime.now().plusDays(2).toString(),
                        Map.of("inn", reservedInn, "name_full", "ООО Ромашка План"))));
        assertEquals("PENDING", createRequestService.handle(new CreateRequest(
                "erp", "active-planned-2", "legal_entity",
                Map.of("inn", reservedInn, "name_full", "Новая организация"))).result());
        var queued = pendingRequests.list("pending", 100).get(0);
        jdbc.update("""
                UPDATE record_version
                SET valid_from = now() - interval '1 minute'
                WHERE entity_id = 1 AND version = 2
                """);
        assertEquals(1, activationService.activateDueVersions());
        var current = records.findCurrentVersion(
                records.findByGoldenKey(1L, "LE-000001").orElseThrow()).orElseThrow();
        assertEquals(2, current.version());
        assertEquals(reservedInn, mapper.readTree(current.value()).get("inn").asText());

        var resolved = transactions.execute(status -> stewardService.cancelPlannedAcceptCreate(
                queued.id(), "steward", "версия уже активна"));
        assertEquals("resolved", resolved.status());
        assertEquals("already_active", resolved.resolution());
        assertEquals("LE-000001", resolved.resultGoldenKey());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM record", Integer.class));
        assertEquals("OK_EXISTING", jdbc.queryForObject(
                "SELECT result FROM create_request_log WHERE request_id = 'active-planned-2'",
                String.class));
        assertEquals("LE-000001", jdbc.queryForObject(
                "SELECT golden_key FROM create_request_log WHERE request_id = 'active-planned-2'",
                String.class));
    }

    @Test
    void archivedMatchKeyGoesToPendingAndStewardReactivates() {
        createRequestService.handle(new CreateRequest(
                "erp", "arch-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        transactions.executeWithoutResult(status -> deactivationService.handle(
                "legal_entity", "LE-000001",
                new DeactivationService.DeactivateRequest("erp", "arch-deactivate",
                        "steward", "дубль контрагента")));

        CreateRequest pendingRequest = new CreateRequest(
                "erp", "arch-2", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка Новая"));
        var pending = createRequestService.handle(pendingRequest);
        assertEquals("PENDING", pending.result());
        assertNull(pending.golden_key());
        assertTrue(pending.errors().get(0).contains("архивной записи LE-000001"));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record WHERE entity_id = 1", Integer.class));
        assertEquals("PENDING", jdbc.queryForObject(
                "SELECT result FROM create_request_log WHERE request_id = 'arch-2'",
                String.class));

        var queued = pendingRequests.list("pending", 100);
        assertEquals(1, queued.size());
        assertEquals("LE-000001", queued.get(0).matchedGoldenKey());
        assertEquals("inn", queued.get(0).matchedAttributeCode());
        assertEquals("archived_key", queued.get(0).conflictType());
        assertEquals("PENDING", createRequestService.handle(pendingRequest).result());
        assertEquals(1, pendingRequests.list("pending", 100).size());

        var resolved = transactions.execute(status -> stewardService.reactivate(
                queued.get(0).id(), "steward", "подтверждено обращение"));
        assertEquals("resolved", resolved.status());
        assertEquals("reactivated", resolved.resolution());
        assertEquals("LE-000001", jdbc.queryForObject(
                "SELECT matched_golden_key FROM create_pending_request WHERE id = ?",
                String.class, queued.get(0).id()));
        assertEquals("OK_EXISTING", jdbc.queryForObject(
                "SELECT result FROM create_request_log WHERE request_id = 'arch-2'",
                String.class));
        assertEquals("LE-000001", jdbc.queryForObject(
                "SELECT golden_key FROM create_request_log WHERE request_id = 'arch-2'",
                String.class));
        assertEquals("active", records.findByGoldenKey(1L, "LE-000001").orElseThrow().status());
        assertTrue(jdbc.queryForObject(
                "SELECT record_active FROM record_version WHERE entity_id = 1 AND version = 1",
                Boolean.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Reactivated'", Integer.class));

        var retry = createRequestService.handle(pendingRequest);
        assertEquals("OK_EXISTING", retry.result());
        assertEquals("LE-000001", retry.golden_key());
    }

    @Test
    void stewardReplacesArchivedMatchKeyAndCreatesNewRecord() throws Exception {
        createRequestService.handle(new CreateRequest(
                "erp", "replace-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        transactions.executeWithoutResult(status -> deactivationService.handle(
                "legal_entity", "LE-000001",
                new DeactivationService.DeactivateRequest("erp", "replace-deactivate",
                        "steward", "дубль контрагента")));
        CreateRequest replacementRequest = new CreateRequest(
                "erp", "replace-2", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка Новая"));
        assertEquals("PENDING", createRequestService.handle(replacementRequest).result());

        var queued = pendingRequests.list("pending", 100).get(0);
        var resolved = transactions.execute(status -> stewardService.replaceKey(
                queued.id(), "steward", "ключ принадлежал ошибочно", "7707083894"));
        assertEquals("resolved", resolved.status());
        assertEquals("key_replaced", resolved.resolution());
        assertEquals("LE-000002", resolved.resultGoldenKey());

        var archivedRecord = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        assertEquals("archived", archivedRecord.status());
        var archivedCurrent = records.findCurrentVersion(archivedRecord).orElseThrow();
        assertEquals(2, archivedCurrent.version());
        assertEquals("7707083894", mapper.readTree(archivedCurrent.value()).get("inn").asText());
        assertEquals("expired", records.findVersion(1L, archivedRecord.id(), 1).orElseThrow().status());

        var createdRecord = records.findByGoldenKey(1L, "LE-000002").orElseThrow();
        assertEquals("active", createdRecord.status());
        assertEquals("7707083893", mapper.readTree(
                records.findCurrentVersion(createdRecord).orElseThrow().value()).get("inn").asText());
        assertEquals("OK_NEW", jdbc.queryForObject(
                "SELECT result FROM create_request_log WHERE request_id = 'replace-2'",
                String.class));
        assertEquals("LE-000002", jdbc.queryForObject(
                "SELECT golden_key FROM create_request_log WHERE request_id = 'replace-2'",
                String.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));

        var retry = createRequestService.handle(replacementRequest);
        assertEquals("OK_NEW", retry.result());
        assertEquals("LE-000002", retry.golden_key());
    }

    @Test
    void uniquePerEntityKeysOnlyConflictWithActiveRecords() {
        long entityId = metamodelService.createEntity(
                "unique_entity", "Уникальные записи", "flat", "UE");
        metamodelService.addAttribute("unique_entity", new AttributeSpec(
                "code", "Код", "string", true, false, true, false, false,
                null, null, null, null, null));
        metamodelService.publish("unique_entity");

        var first = createRequestService.handle(new CreateRequest(
                "erp", "uniq-1", "unique_entity", Map.of("code", "X")));
        assertEquals("OK_NEW", first.result());
        assertEquals("UE-000001", first.golden_key());
        transactions.executeWithoutResult(status -> deactivationService.handle(
                "unique_entity", "UE-000001",
                new DeactivationService.DeactivateRequest("erp", "uniq-deactivate",
                        "steward", "архив")));

        var second = createRequestService.handle(new CreateRequest(
                "erp", "uniq-2", "unique_entity", Map.of("code", "X")));
        assertEquals("OK_NEW", second.result());
        assertEquals("UE-000002", second.golden_key());
        var existing = createRequestService.handle(new CreateRequest(
                "erp", "uniq-3", "unique_entity", Map.of("code", "X")));
        assertEquals("OK_EXISTING", existing.result());
        assertEquals("UE-000002", existing.golden_key());
        assertEquals("OK_EXISTING", jdbc.queryForObject(
                "SELECT result FROM create_request_log WHERE request_id = 'uniq-3'", String.class));
        assertEquals("UE-000002", jdbc.queryForObject(
                "SELECT golden_key FROM create_request_log WHERE request_id = 'uniq-3'", String.class));
        assertEquals("OK_EXISTING", createRequestService.handle(new CreateRequest(
                "erp", "uniq-3", "unique_entity", Map.of("code", "X"))).result());
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record WHERE entity_id = ?", Integer.class, entityId));
        assertEquals("archived", records.findByGoldenKey(entityId, "UE-000001").orElseThrow().status());
        assertEquals("active", records.findByGoldenKey(entityId, "UE-000002").orElseThrow().status());
    }

    @Test
    void updateRejectsKeyValuesHeldByArchivedRecords() {
        createRequestService.handle(new CreateRequest(
                "erp", "arch-update-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        transactions.executeWithoutResult(status -> deactivationService.handle(
                "legal_entity", "LE-000001",
                new DeactivationService.DeactivateRequest("erp", "arch-update-deact",
                        "steward", "дубль")));
        createRequestService.handle(new CreateRequest(
                "erp", "arch-update-2", "legal_entity",
                Map.of("inn", "7801000005", "name_full", "ООО Север")));

        var matchConflict = assertThrows(ApiException.Conflict.class, () ->
                transactions.executeWithoutResult(status -> updateRecordService.handlePatch(
                        "legal_entity", "LE-000002",
                        new UpdateRequest(1, "erp", "arch-update-patch", "steward",
                                "попытка занять архивный ИНН", null,
                                Map.of("inn", "7707083893")))));
        assertTrue(matchConflict.getMessage().contains("архивной записи LE-000001"));
        assertTrue(matchConflict.getMessage().contains("data steward"));
        var second = records.findByGoldenKey(1L, "LE-000002").orElseThrow();
        assertEquals(1, records.findCurrentVersion(second).orElseThrow().version());
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));

        long uniqueEntityId = metamodelService.createEntity(
                "arch_unique", "Архивная уникальность", "flat", "AU");
        metamodelService.addAttribute("arch_unique", new AttributeSpec(
                "code", "Код", "string", true, false, true, false, false,
                null, null, null, null, null));
        metamodelService.publish("arch_unique");
        createRequestService.handle(new CreateRequest(
                "erp", "arch-unique-1", "arch_unique", Map.of("code", "X")));
        transactions.executeWithoutResult(status -> deactivationService.handle(
                "arch_unique", "AU-000001",
                new DeactivationService.DeactivateRequest("erp", "arch-unique-deact",
                        "steward", "архив")));
        createRequestService.handle(new CreateRequest(
                "erp", "arch-unique-2", "arch_unique", Map.of("code", "Y")));

        var uniqueConflict = assertThrows(ApiException.Conflict.class, () ->
                transactions.executeWithoutResult(status -> updateRecordService.handle(
                        "arch_unique", "AU-000002",
                        new UpdateRequest(1, "erp", "arch-unique-put", "steward",
                                "попытка занять архивное значение", null,
                                Map.of("code", "X")))));
        assertTrue(uniqueConflict.getMessage().contains("архивной записи AU-000001"));
        assertTrue(uniqueConflict.getMessage().contains("data steward"));
        var uniqueRecord = records.findByGoldenKey(uniqueEntityId, "AU-000002").orElseThrow();
        assertEquals(1, records.findCurrentVersion(uniqueRecord).orElseThrow().version());
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));
    }

    @Test
    void backdatedUpdateIsExplicitCorrectionOfValidTime() {
        createRequestService.handle(new CreateRequest(
                "erp", "req-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        var record = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        String initialValidFrom = OffsetDateTime.now().minusDays(2).toString();
        jdbc.update("UPDATE record_version SET valid_from = ?::timestamptz WHERE id = ? AND entity_id = 1",
                initialValidFrom, record.currentVersionId());
        String validFrom = OffsetDateTime.now().minusDays(1).toString();
        Map<String, Object> correctedAttributes =
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка Исправленная");

        UpdateRequest withoutReason = new UpdateRequest(
                1, "erp", null, "steward", null, validFrom,
                correctedAttributes);
        assertThrows(ApiException.class, () -> transactions.executeWithoutResult(status ->
                updateRecordService.handle("legal_entity", "LE-000001", withoutReason)));

        UpdateRequest correction = new UpdateRequest(
                1, "erp", null, "steward", "исправление задним числом", validFrom,
                correctedAttributes);
        var updated = transactions.execute(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", correction));

        assertEquals(2, updated.record_version());
        assertEquals(2, recordController.getCurrent("legal_entity", "LE-000001").get("record_version"));
        OffsetDateTime boundary = OffsetDateTime.parse(validFrom);
        var beforeCorrection = records.findVersionAsOf(
                record, boundary.minusSeconds(1).toString()).orElseThrow();
        var atCorrection = records.findVersionAsOf(record, validFrom).orElseThrow();
        assertEquals(1, beforeCorrection.version());
        assertEquals(2, atCorrection.version());
        assertTrue(atCorrection.value().contains("ООО Ромашка Исправленная"));
        assertEquals("исправление задним числом", jdbc.queryForObject(
                """
                SELECT change_reason FROM record_version
                WHERE record_id = ? AND entity_id = 1 AND version = 2
                """,
                String.class, record.id()));
    }

    @Test
    void concurrentRetriesReturnOneLoggedResult() throws Exception {
        CreateRequest request = new CreateRequest(
                "erp", "concurrent-request", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка"));
        List<CreateRequest> requests = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            requests.add(request);
        }

        List<CreateRequestService.CreateResponse> responses = runConcurrent(requests);

        assertTrue(responses.stream().allMatch(response -> response.result().equals("OK_NEW")));
        assertEquals(Set.of("LE-000001"), responses.stream()
                .map(CreateRequestService.CreateResponse::golden_key).collect(java.util.stream.Collectors.toSet()));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM record", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM create_request_log", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class));
    }

    @Test
    void concurrentRequestsWithSameMatchKeyCreateOneRecord() throws Exception {
        List<CreateRequest> requests = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            requests.add(new CreateRequest(
                    "erp", "concurrent-match-" + i, "legal_entity",
                    Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        }

        List<CreateRequestService.CreateResponse> responses = runConcurrent(requests);

        assertEquals(1, responses.stream().filter(response -> response.result().equals("OK_NEW")).count());
        assertEquals(5, responses.stream().filter(response -> response.result().equals("OK_EXISTING")).count());
        assertEquals(1, responses.stream()
                .map(CreateRequestService.CreateResponse::golden_key).distinct().count());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM record", Integer.class));
        assertEquals(6, jdbc.queryForObject("SELECT COUNT(*) FROM create_request_log", Integer.class));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM outbox_event", Integer.class));
    }

    @Test
    void recordListUsesKeysetPaginationAndOnlyIndexedFilters() {
        for (int i = 1; i <= 3; i++) {
            createRequestService.handle(new CreateRequest(
                    "erp", "list-" + i, "legal_entity",
                    Map.of("inn", "770708389" + i, "name_full", "Организация " + i)));
        }

        var first = recordController.list("legal_entity", 2, null, null, Map.of());
        assertEquals(2, first.items().size());
        assertEquals(List.of("LE-000001", "LE-000002"),
                first.items().stream().map(RecordController.RecordListItem::golden_key).toList());
        assertNotNull(first.next_cursor());

        var second = recordController.list("legal_entity", 2, first.next_cursor(), null, Map.of());
        assertEquals(1, second.items().size());
        assertEquals("LE-000003", second.items().get(0).golden_key());
        assertNull(second.next_cursor());

        var filtered = recordController.list(
                "legal_entity", 50, null, null, Map.of("inn", "7707083892"));
        assertEquals(1, filtered.items().size());
        assertEquals("LE-000002", filtered.items().get(0).golden_key());
        assertEquals("Организация 2", filtered.items().get(0).attributes().get("name_full").asText());

        jdbc.update("UPDATE record SET status = 'archived' WHERE golden_key = 'LE-000003'");
        assertEquals(1, recordController.list(
                "legal_entity", 50, null, "archived", Map.of()).items().size());
        assertEquals(3, recordController.list(
                "legal_entity", 500, null, null, Map.of()).items().size());

        var error = assertThrows(ApiException.class, () -> recordController.list(
                "legal_entity", 50, null, null, Map.of("name_full", "Организация 1")));
        assertEquals("атрибут не индексирован: name_full", error.getMessage());
        assertThrows(ApiException.NotFound.class, () -> recordController.list(
                "missing_entity", 50, null, null, Map.of()));
    }

    @Test
    void versionsEndpointReturnsWholeHistoryIncludingFuture() {
        createRequestService.handle(new CreateRequest(
                "erp", "history-create", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "Версия 1")));
        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", new UpdateRequest(
                        1, "erp", null, "editor", "текущая версия", null,
                        Map.of("inn", "7707083893", "name_full", "Версия 2"))));
        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", new UpdateRequest(
                        2, "erp", null, "planner", "будущая версия",
                        OffsetDateTime.now().plusDays(3).toString(),
                        Map.of("inn", "7707083893", "name_full", "Версия 3"))));

        var history = recordController.versions("legal_entity", "LE-000001");

        assertEquals(List.of(3, 2, 1), history.stream()
                .map(RecordController.RecordVersionItem::record_version).toList());
        assertEquals("planned", history.get(0).status());
        assertEquals("approved", history.get(0).workflow_status());
        assertEquals("current", history.get(1).status());
        assertEquals("expired", history.get(2).status());
        assertEquals("Версия 3", history.get(0).attributes().get("name_full").asText());
        assertEquals("planner", history.get(0).author());
        assertEquals("будущая версия", history.get(0).change_reason());
        assertTrue(history.stream().allMatch(version -> version.entity_version() == 1));
        assertThrows(ApiException.NotFound.class, () -> recordController.versions(
                "legal_entity", "LE-999999"));
    }

    @Test
    void contentPackNormalizesYamlAndPublishesAtomically() throws Exception {
        MockMultipartFile pack = contentPack(Map.of(
                "manifest.yaml", """
                        pack: test-pack
                        version: 1.0
                        contents: [composed.yaml, organization.yaml, account.yaml]
                        """,
                "composed.yaml", """
                        composed_types:
                          - code: address
                            name: Адрес
                            fields:
                              - code: city
                                name: Город
                                data_type: string
                                required: true
                        """,
                "organization.yaml", """
                        entity:
                          code: organization
                          name: Организация
                          kind: flat
                          key_prefix: OR
                          match_keys: [inn]
                          attributes:
                            - code: inn
                              name: ИНН
                              data_type: string
                              required: true
                              unique_per_entity: true
                              validation:
                                - {type: regex, pattern: '^\\d{10}$'}
                                - {type: checksum, algorithm: inn10}
                            - code: legal_address
                              name: Адрес
                              data_type: composed
                              composed_type: address
                            - code: status
                              name: Статус
                              data_type: enum
                              enum_options: [active, archived]
                        """,
                "account.yaml", """
                        entity:
                          code: account
                          name: Учётная запись
                          kind: flat
                          key_prefix: AC
                          attributes:
                            - code: organization_ref
                              name: Организация
                              data_type: ref
                              ref_targets: [organization]
                              required: true
                        """));

        var report = transactions.execute(status -> contentPackService.importPack(pack));

        assertNotNull(report);
        assertEquals("test-pack", report.pack());
        assertEquals("1.0", report.version());
        assertEquals(1, report.composed_types());
        assertEquals(2, report.entities());
        assertTrue(report.warnings().stream().anyMatch(warning -> warning.contains("checksum")));
        assertEquals(2, jdbc.queryForObject(
                "SELECT COUNT(*) FROM entity_version ev JOIN entity e ON e.id = ev.entity_id "
                        + "WHERE e.code IN ('organization', 'account') AND ev.status = 'published'",
                Integer.class));
        assertTrue(jdbc.queryForObject(
                "SELECT match_key FROM attribute a JOIN entity_version ev ON ev.id = a.entity_version_id "
                        + "JOIN entity e ON e.id = ev.entity_id WHERE e.code = 'organization' AND a.code = 'inn'",
                Boolean.class));
        JsonNode validation = mapper.readTree(jdbc.queryForObject(
                "SELECT a.validation::text FROM attribute a JOIN entity_version ev ON ev.id = a.entity_version_id "
                        + "JOIN entity e ON e.id = ev.entity_id WHERE e.code = 'organization' AND a.code = 'inn'",
                String.class));
        assertEquals("^\\d{10}$", validation.get("regex").asText());
        assertEquals("checksum", validation.get("rules").get(1).get("type").asText());
        assertEquals("[\"organization\"]", jdbc.queryForObject(
                "SELECT a.ref_targets::text FROM attribute a JOIN entity_version ev ON ev.id = a.entity_version_id "
                        + "JOIN entity e ON e.id = ev.entity_id WHERE e.code = 'account'",
                String.class));
    }

    @Test
    void contentPackRejectsUnknownReferenceAndRollsBackWholePack() throws Exception {
        MockMultipartFile pack = contentPack(Map.of(
                "manifest.yaml", """
                        pack: broken-pack
                        version: 1
                        contents: [composed.yaml, broken.yaml]
                        """,
                "composed.yaml", """
                        composed_types:
                          - {code: contact, name: Контакт, fields: [
                              {code: email, name: Email, data_type: string}]}
                        """,
                "broken.yaml", """
                        entity:
                          code: broken_entity
                          name: Битая сущность
                          key_prefix: BR
                          attributes:
                            - code: target
                              name: Цель
                              data_type: ref
                              ref_targets: [missing_entity]
                        """));

        var error = assertThrows(ApiException.class, () -> transactions.executeWithoutResult(
                status -> contentPackService.importPack(pack)));

        assertTrue(error.getMessage().contains("несуществующую сущность: missing_entity"));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM entity WHERE code = 'broken_entity'", Integer.class));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM composed_type WHERE code = 'contact'", Integer.class));
    }

    @SuppressWarnings("unchecked")
    private List<AttributeView> descriptionAttributes(String entityCode, String version) {
        Map<String, Object> versionData = (Map<String, Object>) metamodelService.describe(entityCode).get(version);
        return (List<AttributeView>) versionData.get("attributes");
    }

    private AttributeSpec attributeSpec(AttributeView attribute) {
        return new AttributeSpec(attribute.code(), attribute.name(), attribute.dataType(),
                attribute.required(), attribute.matchKey(), attribute.uniquePerEntity(),
                attribute.personalData(), attribute.multiple(), attribute.refTargets(),
                attribute.enumOptions(), attribute.enumType(), attribute.composedType(), attribute.validation());
    }

    private MockMultipartFile contentPack(Map<String, String> files) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (var file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(file.getKey()));
                zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return new MockMultipartFile("file", "content-pack.zip", "application/zip", bytes.toByteArray());
    }

    private JsonNode assertOutboxSnapshot(String eventType, int expectedVersion) throws Exception {
        return assertOutboxSnapshot(eventType, expectedVersion, "active");
    }

    private JsonNode assertOutboxSnapshot(String eventType, int expectedVersion,
                                          String expectedRecordStatus) throws Exception {
        String json = jdbc.queryForObject(
                "SELECT payload::text FROM outbox_event WHERE event_type = ?",
                String.class, eventType);
        JsonNode payload = mapper.readTree(json);
        Set<String> fields = new HashSet<>();
        payload.fieldNames().forEachRemaining(fields::add);
        assertEquals(Set.of("golden_key", "record_version", "entity_version", "record_status",
                "valid_from", "valid_to", "attributes"), fields);
        assertEquals("LE-000001", payload.get("golden_key").asText());
        assertEquals(expectedVersion, payload.get("record_version").asInt());
        assertEquals(1, payload.get("entity_version").asInt());
        assertEquals(expectedRecordStatus, payload.get("record_status").asText());
        assertTrue(payload.get("attributes").isObject());
        OffsetDateTime.parse(payload.get("valid_from").asText());
        assertTrue(payload.get("valid_to").isNull());
        return payload;
    }

    private List<CreateRequestService.CreateResponse> runConcurrent(List<CreateRequest> requests)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(requests.size());
        CountDownLatch ready = new CountDownLatch(requests.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<CreateRequestService.CreateResponse>> futures = new ArrayList<>();
            for (CreateRequest request : requests) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return transactions.execute(status -> createRequestService.handle(request));
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            List<CreateRequestService.CreateResponse> responses = new ArrayList<>();
            for (var future : futures) {
                responses.add(future.get(20, TimeUnit.SECONDS));
            }
            return responses;
        } finally {
            start.countDown();
            pool.shutdownNow();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS));
        }
    }
}
