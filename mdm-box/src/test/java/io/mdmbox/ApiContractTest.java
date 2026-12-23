package io.mdmbox;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import io.mdmbox.common.ApiErrorHandler;
import io.mdmbox.common.ApiException;
import io.mdmbox.dq.api.DataQualityController;
import io.mdmbox.dq.service.DataQualityService;
import io.mdmbox.dq.service.DataQualityService.FindingPage;
import io.mdmbox.dq.service.DataQualityService.FindingView;
import io.mdmbox.dq.service.DataQualityService.RuleView;
import io.mdmbox.dq.service.DataQualityService.RunSummary;
import io.mdmbox.metamodel.api.MetamodelController;
import io.mdmbox.metamodel.service.MetamodelService;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.EntityRow;
import io.mdmbox.records.api.RecordController;
import io.mdmbox.records.api.RecordExportController;
import io.mdmbox.records.api.StewardController;
import io.mdmbox.records.api.StewardTaskController;
import io.mdmbox.records.service.AttributeMasker;
import io.mdmbox.records.service.CreateRequestService;
import io.mdmbox.records.service.CreateRequestService.CreateRequest;
import io.mdmbox.records.service.CreateRequestService.CreateResponse;
import io.mdmbox.records.service.DeactivationService;
import io.mdmbox.records.service.DeactivationService.DeactivateResponse;
import io.mdmbox.records.service.RecordExportService;
import io.mdmbox.records.service.StewardService;
import io.mdmbox.records.service.StewardTaskService;
import io.mdmbox.records.service.StewardTaskService.TaskView;
import io.mdmbox.records.service.UpdateRecordService;
import io.mdmbox.records.service.UpdateRecordService.UpdateResponse;
import io.mdmbox.records.store.PendingRequestRepository.PendingRequestRow;
import io.mdmbox.records.store.RecordRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.resource.NoResourceFoundException;

class ApiContractTest {

    private CreateRequestService createRequests;
    private UpdateRecordService updateRecords;
    private DeactivationService deactivations;
    private StewardService steward;
    private StewardTaskService stewardTaskService;
    private RecordExportService exports;
    private DataQualityService checks;
    private MetamodelRepository metamodelRepository;
    private RecordRepository recordRepository;
    private MetamodelService metamodelService;
    private MockMvc recordsMvc;
    private MockMvc stewardMvc;
    private MockMvc stewardTaskMvc;
    private MockMvc exportMvc;
    private MockMvc checksMvc;
    private MockMvc metamodelMvc;

    @BeforeEach
    void setUp() {
        createRequests = mock(CreateRequestService.class);
        updateRecords = mock(UpdateRecordService.class);
        deactivations = mock(DeactivationService.class);
        steward = mock(StewardService.class);
        stewardTaskService = mock(StewardTaskService.class);
        exports = mock(RecordExportService.class);
        checks = mock(DataQualityService.class);
        metamodelRepository = mock(MetamodelRepository.class);
        recordRepository = mock(RecordRepository.class);
        metamodelService = mock(MetamodelService.class);
        ObjectMapper mapper = new ObjectMapper()
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .registerModule(new JavaTimeModule());
        var converter = new MappingJackson2HttpMessageConverter(mapper);
        recordsMvc = MockMvcBuilders.standaloneSetup(new RecordController(
                createRequests, updateRecords, deactivations, recordRepository,
                metamodelRepository, new AttributeMasker(mapper), mapper)).setMessageConverters(converter).build();
        stewardMvc = MockMvcBuilders.standaloneSetup(
                new StewardController(steward, metamodelRepository, new AttributeMasker(mapper), mapper))
                .setMessageConverters(converter).build();
        stewardTaskMvc = MockMvcBuilders.standaloneSetup(
                new StewardTaskController(stewardTaskService)).setMessageConverters(converter).build();
        metamodelMvc = MockMvcBuilders.standaloneSetup(
                new MetamodelController(metamodelService, mapper)).setMessageConverters(converter).build();
        exportMvc = MockMvcBuilders.standaloneSetup(
                new RecordExportController(exports)).build();
        checksMvc = MockMvcBuilders.standaloneSetup(
                new DataQualityController(checks)).setMessageConverters(converter).build();
    }

    @Test
    void unknownApiEndpointReturnsFriendlyRussian404() throws Exception {
        ObjectMapper mapper = new ObjectMapper()
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .registerModule(new JavaTimeModule());
        MockMvc missingMvc = MockMvcBuilders.standaloneSetup(new MissingEndpointProbe())
                .setControllerAdvice(new ApiErrorHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(mapper))
                .build();
        missingMvc.perform(get("/api/steward/pending-requests"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("Not Found"))
                .andExpect(jsonPath("$.message").value(containsString("API-метод не найден")))
                .andExpect(jsonPath("$.message").value(containsString("перезапустите")))
                .andExpect(jsonPath("$.path").value("/api/steward/pending-requests"));
    }

    @RestController
    static class MissingEndpointProbe {
        @GetMapping("/api/steward/pending-requests")
        public void missing() throws NoResourceFoundException {
            throw new NoResourceFoundException(HttpMethod.GET, "api/steward/pending-requests");
        }
    }

    @Test
    void createRequestUsesDomainSpecificHttpStatuses() throws Exception {
        when(createRequests.handle(any())).thenReturn(
                new CreateResponse("OK_NEW", "LE-000001", null),
                new CreateResponse("OK_EXISTING", "LE-000001", null),
                new CreateResponse("PENDING", null, java.util.List.of("передан data steward")),
                new CreateResponse("REJECTED", null, java.util.List.of("битый ИНН")));

        var request = post("/api/records/create-request")
                .contentType(MediaType.APPLICATION_JSON).content("{}");
        recordsMvc.perform(request).andExpect(status().isCreated());
        recordsMvc.perform(request).andExpect(status().isOk());
        recordsMvc.perform(request).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.result").value("PENDING"));
        recordsMvc.perform(request).andExpect(status().isUnprocessableEntity());
    }

    @Test
    void createRequestBindsUniformRequestFieldNames() throws Exception {
        when(createRequests.handle(any())).thenReturn(
                new CreateResponse("OK_EXISTING", "LE-000001", null));

        recordsMvc.perform(post("/api/records/create-request")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"request_source_system\":\"erp\",\"request_id\":\"req-1\","
                                + "\"entity_code\":\"legal_entity\",\"attributes\":{}}"))
                .andExpect(status().isOk());

        ArgumentCaptor<CreateRequest> captor = ArgumentCaptor.forClass(CreateRequest.class);
        verify(createRequests).handle(captor.capture());
        org.junit.jupiter.api.Assertions.assertEquals(
                "erp", captor.getValue().request_source_system());
        org.junit.jupiter.api.Assertions.assertEquals("req-1", captor.getValue().request_id());
    }

    @Test
    void recordReadExposesRecordAndEntityVersionWithoutInternalIds() throws Exception {
        when(metamodelRepository.findEntityByCode("legal_entity")).thenReturn(Optional.of(
                new EntityRow(1L, "legal_entity", "Юридическое лицо", "flat", "LE", "active")));
        RecordRepository.RecordRow record = new RecordRepository.RecordRow(
                10L, 1L, "LE-000001", "active", 100L);
        RecordRepository.VersionRow version = new RecordRepository.VersionRow(
                100L, 10L, 7L, 2, "{\"inn\":\"7707083893\"}",
                "2026-01-01T00:00:00Z", null, "approved", null, "current");
        when(recordRepository.findByGoldenKey(1L, "LE-000001")).thenReturn(Optional.of(record));
        when(recordRepository.findCurrentVersion(record)).thenReturn(Optional.of(version));
        when(metamodelRepository.versionNumbers(List.of(7L))).thenReturn(Map.of(7L, 3));
        when(metamodelRepository.attributesOf(7L)).thenReturn(List.of());

        recordsMvc.perform(get("/api/records/legal_entity/LE-000001"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.record_version").value(2))
                .andExpect(jsonPath("$.entity_version").value(3))
                .andExpect(jsonPath("$.valid_from").value("2026-01-01T00:00:00Z"))
                .andExpect(jsonPath("$.valid_to").value(nullValue()))
                .andExpect(jsonPath("$.version").doesNotExist())
                .andExpect(jsonPath("$.entity_version_id").doesNotExist());

        when(recordRepository.findVersionHistory(1L, 10L)).thenReturn(List.of(
                new RecordRepository.VersionHistoryRow(2, 7L, "2026-01-01T00:00:00Z",
                        null, "steward", "правка", "{\"inn\":\"7707083893\"}",
                        "approved", null, "current")));
        recordsMvc.perform(get("/api/records/legal_entity/LE-000001/versions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].record_version").value(2))
                .andExpect(jsonPath("$[0].entity_version").value(3))
                .andExpect(jsonPath("$[0].valid_to").value(nullValue()))
                .andExpect(jsonPath("$[0].version").doesNotExist())
                .andExpect(jsonPath("$[0].entity_version_id").doesNotExist());
    }

    @Test
    void stewardPendingRequestsUseSnakeCaseAndDecisions() throws Exception {
        OffsetDateTime now = OffsetDateTime.now();
        when(metamodelRepository.findEntityByCode("legal_entity")).thenReturn(Optional.of(
                new EntityRow(1L, "legal_entity", "Юридическое лицо", "flat", "LE", "active")));
        when(metamodelRepository.findPublished(1L)).thenReturn(Optional.of(
                new MetamodelRepository.VersionRow(5L, 1L, 1, "published", now)));
        when(metamodelRepository.attributesOf(5L)).thenReturn(List.of());
        UUID id = UUID.randomUUID();
        PendingRequestRow pending = new PendingRequestRow(id, "erp", "req-1", "legal_entity",
                "{\"inn\":\"7707083893\"}", "LE-000001", "inn", "archived_key", "pending", null, null,
                null, null, now, null);
        when(steward.list("pending", 100)).thenReturn(List.of(pending));

        stewardMvc.perform(get("/api/steward/pending-requests"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].request_source_system").value("erp"))
                .andExpect(jsonPath("$[0].request_id").value("req-1"))
                .andExpect(jsonPath("$[0].matched_golden_key").value("LE-000001"))
                .andExpect(jsonPath("$[0].matched_attribute_code").value("inn"))
                .andExpect(jsonPath("$[0].conflict_type").value("archived_key"))
                .andExpect(jsonPath("$[0].attributes").value("{\"inn\":\"7707083893\"}"))
                .andExpect(jsonPath("$[0].created_at").exists())
                .andExpect(jsonPath("$[0].sourceRequestId").doesNotExist());

        PendingRequestRow resolved = new PendingRequestRow(id, "erp", "req-1", "legal_entity",
                "{\"inn\":\"7707083893\"}", "LE-000001", "inn", "archived_key", "resolved", "reactivated",
                "LE-000001", "steward", "подтверждено", now, now);
        when(steward.reactivate(id, "steward", "подтверждено")).thenReturn(resolved);
        stewardMvc.perform(post("/api/steward/pending-requests/" + id + "/reactivate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"author\":\"steward\",\"reason\":\"подтверждено\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolution").value("reactivated"))
                .andExpect(jsonPath("$.result_golden_key").value("LE-000001"));

        PendingRequestRow replaced = new PendingRequestRow(id, "erp", "req-1", "legal_entity",
                "{\"inn\":\"7707083893\"}", "LE-000001", "inn", "archived_key", "resolved", "key_replaced",
                "LE-000002", "steward", "ключ ошибочный", now, now);
        when(steward.replaceKey(id, "steward", "ключ ошибочный", "7707083894"))
                .thenReturn(replaced);
        stewardMvc.perform(post("/api/steward/pending-requests/" + id + "/replace-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"author\":\"steward\",\"reason\":\"ключ ошибочный\","
                                + "\"new_value\":\"7707083894\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resolution").value("key_replaced"))
                .andExpect(jsonPath("$.result_golden_key").value("LE-000002"));

        PendingRequestRow planned = new PendingRequestRow(id, "erp", "req-1", "legal_entity",
                "{\"inn\":\"7707083893\"}", "LE-000001", "inn", "planned_key", "resolved",
                "planned_cancelled", "LE-000002", "steward", "отмена плана", now, now);
        when(steward.cancelPlannedAcceptCreate(id, "steward", "отмена плана")).thenReturn(planned);
        stewardMvc.perform(post("/api/steward/pending-requests/" + id + "/cancel-planned-accept-create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"author\":\"steward\",\"reason\":\"отмена плана\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.conflict_type").value("planned_key"))
                .andExpect(jsonPath("$.resolution").value("planned_cancelled"))
                .andExpect(jsonPath("$.result_golden_key").value("LE-000002"));
    }

    @Test
    void deactivateReturnsSnakeCaseResultAndConflictIs409() throws Exception {
        when(deactivations.handle(eq("legal_entity"), eq("LE-000001"), any()))
                .thenReturn(new DeactivateResponse("LE-000001", "archived", 2));

        recordsMvc.perform(post("/api/records/legal_entity/LE-000001/deactivate")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"author\":\"steward\",\"change_reason\":\"дубль\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.golden_key").value("LE-000001"))
                .andExpect(jsonPath("$.status").value("archived"))
                .andExpect(jsonPath("$.record_version").value(2))
                .andExpect(jsonPath("$.version").doesNotExist());

        doThrow(ApiException.conflict("запись уже archived: LE-000001"))
                .when(deactivations).handle(eq("legal_entity"), eq("LE-000001"), any());
        recordsMvc.perform(post("/api/records/legal_entity/LE-000001/deactivate")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isConflict());
    }

    @Test
    void patchUpdateUsesPatchEndpointAndReturnsUpdatedVersion() throws Exception {
        when(updateRecords.handlePatch(eq("legal_entity"), eq("LE-000001"), any()))
                .thenReturn(new UpdateResponse("LE-000001", 2, 1));

        recordsMvc.perform(patch("/api/records/legal_entity/LE-000001")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"expected_version\":1,\"author\":\"steward\",\"attributes\":{\"name_full\":\"Новое\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.golden_key").value("LE-000001"))
                .andExpect(jsonPath("$.record_version").value(2))
                .andExpect(jsonPath("$.version").doesNotExist())
                .andExpect(jsonPath("$.entity_version").value(1));
    }

    @Test
    void missingRecordIs404AndMalformedAsOfIs400() throws Exception {
        when(metamodelRepository.findEntityByCode("legal_entity")).thenReturn(Optional.empty());
        recordsMvc.perform(get("/api/records/legal_entity/LE-000001"))
                .andExpect(status().isNotFound());
        recordsMvc.perform(get("/api/records/legal_entity/LE-000001")
                        .param("asOf", "not-a-date"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void exportReturnsCsvAttachment() throws Exception {
        when(exports.export(eq("legal_entity"), any())).thenReturn(
                new RecordExportService.CsvFile("legal_entity_current.csv",
                        "\uFEFFgolden_key\nLE-000001\n".getBytes(StandardCharsets.UTF_8), 1));

        exportMvc.perform(post("/api/records/export/legal_entity")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"mode\":\"current\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition",
                        "attachment; filename=\"legal_entity_current.csv\""))
                .andExpect(header().string("X-Export-Rows", "1"))
                .andExpect(content().contentTypeCompatibleWith("text/csv"));
    }

    @Test
    void dataQualityRuleCreateAndRunUseSnakeCase() throws Exception {
        OffsetDateTime now = OffsetDateTime.now();
        when(checks.createRule(any())).thenReturn(new RuleView("le_inn", "ИНН", "legal_entity",
                "inn", "regex", "error", Map.of("pattern", "^\\d{10}$"), "проверка",
                "active", now, now));
        checksMvc.perform(post("/api/checks/rules")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"le_inn\",\"name\":\"ИНН\",\"entity_code\":\"legal_entity\","
                                + "\"attribute_code\":\"inn\",\"rule_type\":\"regex\","
                                + "\"params\":{\"pattern\":\"^\\\\d{10}$\"}}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.entity_code").value("legal_entity"))
                .andExpect(jsonPath("$.attribute_code").value("inn"))
                .andExpect(jsonPath("$.rule_type").value("regex"))
                .andExpect(jsonPath("$.params.pattern").value("^\\d{10}$"));

        UUID runId = UUID.randomUUID();
        RunSummary summary = new RunSummary(
                runId, "legal_entity", "completed", now, now, 2, 1, 1, 1, null);
        when(checks.run(any())).thenReturn(summary);
        when(checks.getRun(runId)).thenReturn(summary);
        when(checks.findings(eq(runId), eq(100), isNull())).thenReturn(new FindingPage(
                List.of(new FindingView("le_inn", "ИНН", "error", "legal_entity", "LE-000001",
                        "inn", "значение не соответствует шаблону")), null));
        checksMvc.perform(post("/api/checks/runs")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"entity_code\":\"legal_entity\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(runId.toString()))
                .andExpect(jsonPath("$.records_checked").value(2))
                .andExpect(jsonPath("$.findings").value(1));
        checksMvc.perform(get("/api/checks/runs/" + runId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("completed"))
                .andExpect(jsonPath("$.findings").value(1));
        checksMvc.perform(get("/api/checks/runs/" + runId + "/findings"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].golden_key").value("LE-000001"))
                .andExpect(jsonPath("$.items[0].rule_code").value("le_inn"))
                .andExpect(jsonPath("$.next_cursor").doesNotExist());
    }

    @Test
    void dataQualityConflictsAndArchiveStatuses() throws Exception {
        doThrow(ApiException.conflict("правило уже существует: le_inn"))
                .when(checks).createRule(any());
        checksMvc.perform(post("/api/checks/rules")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isConflict());

        checksMvc.perform(delete("/api/checks/rules/le_inn"))
                .andExpect(status().isNoContent());
    }

    @Test
    void stewardTasksUseSnakeCaseAndDecisions() throws Exception {
        OffsetDateTime now = OffsetDateTime.now();
        UUID id = UUID.randomUUID();
        ObjectMapper mapper = new ObjectMapper();
        TaskView task = new TaskView(id, "dq_rule_review", "legal_entity", "inn",
                "le_inn", mapper.readTree("{\"change\":\"format_changed\"}"), "open",
                null, null, null, now, null);
        when(stewardTaskService.list("open", "dq_rule_review", 100)).thenReturn(List.of(task));
        stewardTaskMvc.perform(get("/api/steward/tasks")
                        .param("status", "open")
                        .param("task_type", "dq_rule_review"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id.toString()))
                .andExpect(jsonPath("$[0].task_type").value("dq_rule_review"))
                .andExpect(jsonPath("$[0].attribute_code").value("inn"))
                .andExpect(jsonPath("$[0].rule_code").value("le_inn"))
                .andExpect(jsonPath("$[0].details.change").value("format_changed"))
                .andExpect(jsonPath("$[0].taskType").doesNotExist());

        TaskView resolved = new TaskView(id, "dq_rule_review", "legal_entity", "inn",
                "le_inn", mapper.readTree("{\"change\":\"format_changed\"}"), "resolved",
                "steward", "resolved", "правило обновлено", now, now);
        when(stewardTaskService.resolve(id, "steward", "правило обновлено"))
                .thenReturn(resolved);
        stewardTaskMvc.perform(post("/api/steward/tasks/" + id + "/resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"author\":\"steward\",\"reason\":\"правило обновлено\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("resolved"))
                .andExpect(jsonPath("$.resolution").value("resolved"))
                .andExpect(jsonPath("$.reason").value("правило обновлено"));
    }

    @Test
    void publishReturnsCreatedDqTaskCount() throws Exception {
        when(metamodelService.publishDetails("legal_entity")).thenReturn(
                new MetamodelService.PublishReport(2, 1));
        metamodelMvc.perform(post("/api/metamodel/entities/legal_entity/publish"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.published_version").value(2))
                .andExpect(jsonPath("$.dq_tasks_created").value(1));
    }

    @Test
    void metamodelResponsesUseSnakeCase() throws Exception {
        EntityRow entity = new EntityRow(1, "legal_entity", "Юридическое лицо", "flat", "LE", "active");
        when(metamodelService.describe("legal_entity")).thenReturn(Map.of(
                "entity", io.mdmbox.metamodel.service.MetamodelService.EntityView.from(entity),
                "published", Map.of("version", 1, "attributes", List.of(
                        new io.mdmbox.metamodel.service.MetamodelService.AttributeView(
                                "inn", "ИНН", "string", true, true, true, false, false,
                                null, null, null, null, "{\"regex\":\"^\\\\d{10}$\"}",
                                "none", null, false)))));
        when(metamodelService.list()).thenReturn(List.of(
                io.mdmbox.metamodel.service.MetamodelService.EntityView.from(entity)));

        metamodelMvc.perform(get("/api/metamodel/entities"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("legal_entity"))
                .andExpect(jsonPath("$[0].id").doesNotExist());
        metamodelMvc.perform(get("/api/metamodel/entities/legal_entity"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.entity.id").doesNotExist())
                .andExpect(jsonPath("$.published.attributes[0].id").doesNotExist())
                .andExpect(jsonPath("$.entity.key_prefix").value("LE"))
                .andExpect(jsonPath("$.entity.keyPrefix").doesNotExist())
                .andExpect(jsonPath("$.published.attributes[0].data_type").value("string"))
                .andExpect(jsonPath("$.published.attributes[0].match_key").value(true))
                .andExpect(jsonPath("$.published.attributes[0].unique_per_entity").value(true))
                .andExpect(jsonPath("$.published.attributes[0].multiple").value(false))
                .andExpect(jsonPath("$.published.attributes[0].masking_policy").value("none"))
                .andExpect(jsonPath("$.published.attributes[0].maskingFields").doesNotExist())
                .andExpect(jsonPath("$.published.attributes[0].dataType").doesNotExist());
    }

    @Test
    void duplicateAttributeIs409AndNewMetamodelObjectsAre201() throws Exception {
        doThrow(ApiException.conflict("атрибут уже существует в draft: inn"))
                .when(metamodelService).addAttribute(eq("legal_entity"), any());
        metamodelMvc.perform(post("/api/metamodel/entities/legal_entity/attributes")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isConflict());

        when(metamodelService.createEntity("legal_entity", "Юридическое лицо", "flat", "LE"))
                .thenReturn(1L);
        metamodelMvc.perform(post("/api/metamodel/entities")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"legal_entity\",\"name\":\"Юридическое лицо\","
                                + "\"kind\":\"flat\",\"key_prefix\":\"LE\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("legal_entity"))
                .andExpect(jsonPath("$.id").doesNotExist());
    }

    @Test
    void deleteDraftEndpointReturnsJson() throws Exception {
        when(metamodelService.deleteDraft("legal_entity")).thenReturn(3);
        metamodelMvc.perform(delete("/api/metamodel/entities/legal_entity/draft"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted_version").value(3));
    }

    @Test
    void saveDraftEndpointReturnsSnakeCaseVersion() throws Exception {
        when(metamodelService.saveDraft(eq("legal_entity"), any())).thenReturn(3);
        metamodelMvc.perform(put("/api/metamodel/entities/legal_entity/draft")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"attributes\":[{\"code\":\"inn\",\"name\":\"ИНН\","
                                + "\"data_type\":\"string\",\"required\":true}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(3));
    }

    @Test
    void draftAttributeEndpointsReturnJsonAndDomainStatuses() throws Exception {
        metamodelMvc.perform(put("/api/metamodel/entities/legal_entity/draft/attributes/inn")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"inn\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.updated").value("inn"));
        metamodelMvc.perform(delete("/api/metamodel/entities/legal_entity/draft/attributes/inn"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deleted").value("inn"));

        doThrow(new ApiException("код атрибута в пути и теле не совпадает"))
                .when(metamodelService).updateAttribute(eq("legal_entity"), eq("inn"), any());
        metamodelMvc.perform(put("/api/metamodel/entities/legal_entity/draft/attributes/inn")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"code\":\"other\"}"))
                .andExpect(status().isBadRequest());
        doThrow(ApiException.notFound("атрибут не найден в draft: inn"))
                .when(metamodelService).deleteAttribute("legal_entity", "inn");
        metamodelMvc.perform(delete("/api/metamodel/entities/legal_entity/draft/attributes/inn"))
                .andExpect(status().isNotFound());
        doThrow(ApiException.conflict("нет черновика"))
                .when(metamodelService).deleteAttribute("no_draft", "inn");
        metamodelMvc.perform(delete("/api/metamodel/entities/no_draft/draft/attributes/inn"))
                .andExpect(status().isConflict());
    }
}
