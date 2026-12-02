package io.mdmbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.integration.outbox.OutboxController;
import io.mdmbox.integration.outbox.OutboxService;
import io.mdmbox.metamodel.generation.GenerationService;
import io.mdmbox.metamodel.service.MetamodelService;
import io.mdmbox.metamodel.service.MetamodelService.AttributeSpec;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.records.api.RecordController;
import io.mdmbox.records.service.CreateRequestService;
import io.mdmbox.records.service.CsvImportService;
import io.mdmbox.records.service.RecordActivationService;
import io.mdmbox.records.service.CreateRequestService.CreateRequest;
import io.mdmbox.records.service.RecordValidator;
import io.mdmbox.records.service.UpdateRecordService;
import io.mdmbox.records.service.UpdateRecordService.UpdateRequest;
import io.mdmbox.records.store.RecordRepository;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

/**
 * Сквозной сценарий MVP на embedded PostgreSQL:
 * метамодель -> публикация (генерация физики) -> create-request ->
 * идемпотентность -> матчинг -> чтение -> обновление -> outbox.
 */
class EndToEndTest {

    private MetamodelService metamodelService;
    private CreateRequestService createRequestService;
    private CsvImportService csvImportService;
    private UpdateRecordService updateRecordService;
    private RecordActivationService activationService;
    private OutboxController outboxController;
    private RecordController recordController;
    private RecordRepository records;
    private JdbcTemplate jdbc;
    private TransactionTemplate transactions;

    @BeforeEach
    void setUp() {
        EmbeddedPostgres pg;
        try {
            pg = EmbeddedPostgres.start();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        DataSource ds = pg.getPostgresDatabase();
        Flyway.configure().dataSource(ds).locations("classpath:db/migration").load().migrate();

        jdbc = new JdbcTemplate(ds);
        transactions = new TransactionTemplate(new DataSourceTransactionManager(ds));
        ObjectMapper mapper = new ObjectMapper();
        MetamodelRepository metamodelRepo = new MetamodelRepository(jdbc);
        records = new RecordRepository(jdbc);
        OutboxService outbox = new OutboxService(jdbc, mapper);
        outboxController = new OutboxController(jdbc, mapper);
        metamodelService = new MetamodelService(metamodelRepo, new GenerationService(jdbc));
        RecordValidator validator = new RecordValidator(mapper);
        createRequestService = new CreateRequestService(
                jdbc, mapper, metamodelRepo, records, outbox, validator);
        csvImportService = new CsvImportService(mapper, createRequestService, metamodelRepo,
                transactions.getTransactionManager(), 2);
        updateRecordService = new UpdateRecordService(mapper, metamodelRepo, records, outbox, validator);
        activationService = new RecordActivationService(
                mapper, records, outbox, transactions.getTransactionManager());
        recordController = new RecordController(
                createRequestService, updateRecordService, records, metamodelRepo, mapper);

        // Сущность legal_entity: ИНН — match key + unique + regex
        metamodelService.createEntity("legal_entity", "Юридическое лицо", "flat", "LE");
        metamodelService.addAttribute("legal_entity", new AttributeSpec(
                "inn", "ИНН", "string", true, true, true, false,
                null, null, null, "{\"regex\": \"^\\\\d{10}$\"}"));
        metamodelService.addAttribute("legal_entity", new AttributeSpec(
                "name_full", "Полное наименование", "string", true, false, false, false,
                null, null, null, null));
        metamodelService.publish("legal_entity");
    }

    @Test
    void describeSupportsMissingPublishedOrDraft() {
        metamodelService.createEntity("new_entity", "Новая сущность", "flat", "NE");

        var initial = metamodelService.describe("new_entity");
        assertNull(initial.get("published"));
        assertNotNull(initial.get("draft"));

        metamodelService.addAttribute("new_entity", new AttributeSpec(
                "name", "Наименование", "string", true, false, false, false,
                null, null, null, null));
        metamodelService.publish("new_entity");

        var published = metamodelService.describe("new_entity");
        assertNotNull(published.get("published"));
        assertNull(published.get("draft"));
    }

    @Test
    void fullCycle() {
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
        assertEquals(1, envelope.get("entity_version"));
        assertEquals(1, envelope.get("schema_version"));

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
                1, "erp", "update-1", "steward", "уточнение наименования", null,
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка Новая"));
        var updated = transactions.execute(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", updateRequest));
        assertEquals("LE-000001", updated.golden_key());
        assertEquals(2, updated.version());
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
        assertEquals(1, updateEnvelope.get("entity_version"));
        assertEquals("erp", updateEnvelope.get("source_system"));
        assertEquals("update-1", updateEnvelope.get("correlation_id"));
        assertTrue(updateEnvelope.get("payload").toString().contains("ООО Ромашка Новая"));
        assertTrue(updateEnvelope.get("payload").toString().contains("7707083893"));
        assertEquals("2", jdbc.queryForObject(
                "SELECT payload->>'version' FROM outbox_event WHERE event_type = 'Updated'",
                String.class));
        assertEquals("1", jdbc.queryForObject(
                "SELECT payload->>'entity_version' FROM outbox_event WHERE event_type = 'Updated'",
                String.class));
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM outbox_event WHERE event_type = 'Updated'", Integer.class));

        var latestEvents = outboxController.list("legal_entity", 1);
        assertEquals(1, latestEvents.size());
        assertEquals("Updated", latestEvents.get(0).event_type());
        assertEquals(2, latestEvents.get(0).payload().get("version").asInt());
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
    }

    @Test
    void invalidUpdateDoesNotChangeRecord() {
        createRequestService.handle(new CreateRequest(
                "erp", "req-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        var before = records.findByGoldenKey(1L, "LE-000001").orElseThrow();

        assertThrows(ApiException.class, () -> transactions.executeWithoutResult(status ->
                updateRecordService.handle("legal_entity", "LE-000001", new UpdateRequest(
                        1, "erp", "bad-update", "steward", "битый ИНН", null,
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
    void futureUpdateClosesIntervalButDoesNotActivateVersion() {
        createRequestService.handle(new CreateRequest(
                "erp", "req-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        var before = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        String validFrom = OffsetDateTime.now().plusDays(2).toString();
        UpdateRequest request = new UpdateRequest(
                1, "erp", "future-1", "steward", "плановое изменение", validFrom,
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка Будущая"));

        var updated = transactions.execute(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", request));

        assertEquals(2, updated.version());
        assertEquals(1, updated.entity_version());
        var after = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        assertEquals(before.currentVersionId(), after.currentVersionId());
        assertEquals(1, recordController.getCurrent("legal_entity", "LE-000001").get("version"));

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
                1, "erp", "urgent-1", "steward", "срочное изменение", null,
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
        assertEquals(2, recordController.getCurrent("legal_entity", "LE-000001").get("version"));
        var activationEnvelope = jdbc.queryForMap(
                "SELECT * FROM outbox_event WHERE event_type = 'Updated'");
        assertNotNull(activationEnvelope.get("message_id"));
        assertEquals("legal_entity", activationEnvelope.get("entity_type"));
        assertEquals("LE-000001", activationEnvelope.get("entity_key"));
        assertEquals(1, activationEnvelope.get("entity_version"));
        assertEquals(1, activationEnvelope.get("schema_version"));
        assertEquals("erp", activationEnvelope.get("source_system"));
        assertEquals("future-1", activationEnvelope.get("correlation_id"));
        assertTrue(activationEnvelope.get("payload").toString().contains("ООО Ромашка Будущая"));
        assertEquals("2", jdbc.queryForObject(
                "SELECT payload->>'version' FROM outbox_event WHERE event_type = 'Updated'",
                String.class));
        assertEquals("1", jdbc.queryForObject(
                "SELECT payload->>'entity_version' FROM outbox_event WHERE event_type = 'Updated'",
                String.class));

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
        assertEquals("catalog.csv:1", report.rows().get(0).source_request_id());
        assertEquals("catalog.csv:2", report.rows().get(1).source_request_id());
        assertEquals("catalog.csv:3", report.rows().get(2).source_request_id());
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
    }

    @Test
    void cancelledFutureVersionAllowsUrgentUpdate() {
        createRequestService.handle(new CreateRequest(
                "erp", "req-1", "legal_entity",
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка")));
        String validFrom = OffsetDateTime.now().plusDays(2).toString();
        UpdateRequest future = new UpdateRequest(
                1, "erp", "future-to-cancel", "steward", "плановое изменение", validFrom,
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка Будущая"));
        transactions.executeWithoutResult(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", future));

        transactions.executeWithoutResult(status -> recordController.cancelScheduledVersion(
                "legal_entity", "LE-000001", 2));

        var record = records.findByGoldenKey(1L, "LE-000001").orElseThrow();
        assertEquals(1, records.findCurrentVersion(record).orElseThrow().version());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM record_version WHERE record_id = ? AND entity_id = 1",
                Integer.class, record.id()));
        assertTrue(jdbc.queryForObject(
                "SELECT valid_to = 'infinity' FROM record_version WHERE id = ? AND entity_id = 1",
                Boolean.class, record.currentVersionId()));

        UpdateRequest urgent = new UpdateRequest(
                1, "erp", "urgent-after-cancel", "steward", "срочное изменение", null,
                Map.of("inn", "7707083893", "name_full", "ООО Ромашка Срочная"));
        var updated = transactions.execute(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", urgent));
        assertEquals(2, updated.version());
        assertEquals(2, recordController.getCurrent("legal_entity", "LE-000001").get("version"));
        assertEquals(1, jdbc.queryForObject(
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
                1, "erp", "backdated-without-reason", "steward", null, validFrom,
                correctedAttributes);
        assertThrows(ApiException.class, () -> transactions.executeWithoutResult(status ->
                updateRecordService.handle("legal_entity", "LE-000001", withoutReason)));

        UpdateRequest correction = new UpdateRequest(
                1, "erp", "backdated-1", "steward", "исправление задним числом", validFrom,
                correctedAttributes);
        var updated = transactions.execute(status -> updateRecordService.handle(
                "legal_entity", "LE-000001", correction));

        assertEquals(2, updated.version());
        assertEquals(2, recordController.getCurrent("legal_entity", "LE-000001").get("version"));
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
}
