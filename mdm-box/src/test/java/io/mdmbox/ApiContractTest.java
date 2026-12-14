package io.mdmbox;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.api.MetamodelController;
import io.mdmbox.metamodel.service.MetamodelService;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.metamodel.store.MetamodelRepository.AttributeRow;
import io.mdmbox.metamodel.store.MetamodelRepository.EntityRow;
import io.mdmbox.records.api.RecordController;
import io.mdmbox.records.api.RecordExportController;
import io.mdmbox.records.service.AttributeMasker;
import io.mdmbox.records.service.CreateRequestService;
import io.mdmbox.records.service.CreateRequestService.CreateResponse;
import io.mdmbox.records.service.DeactivationService;
import io.mdmbox.records.service.DeactivationService.DeactivateResponse;
import io.mdmbox.records.service.RecordExportService;
import io.mdmbox.records.service.UpdateRecordService;
import io.mdmbox.records.store.RecordRepository;

class ApiContractTest {

    private CreateRequestService createRequests;
    private UpdateRecordService updateRecords;
    private DeactivationService deactivations;
    private RecordExportService exports;
    private MetamodelRepository metamodelRepository;
    private MetamodelService metamodelService;
    private MockMvc recordsMvc;
    private MockMvc exportMvc;
    private MockMvc metamodelMvc;

    @BeforeEach
    void setUp() {
        createRequests = mock(CreateRequestService.class);
        updateRecords = mock(UpdateRecordService.class);
        deactivations = mock(DeactivationService.class);
        exports = mock(RecordExportService.class);
        metamodelRepository = mock(MetamodelRepository.class);
        metamodelService = mock(MetamodelService.class);
        ObjectMapper mapper = new ObjectMapper()
                .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        var converter = new MappingJackson2HttpMessageConverter(mapper);
        recordsMvc = MockMvcBuilders.standaloneSetup(new RecordController(
                createRequests, updateRecords, deactivations, mock(RecordRepository.class),
                metamodelRepository, new AttributeMasker(mapper), mapper)).setMessageConverters(converter).build();
        metamodelMvc = MockMvcBuilders.standaloneSetup(
                new MetamodelController(metamodelService, mapper)).setMessageConverters(converter).build();
        exportMvc = MockMvcBuilders.standaloneSetup(
                new RecordExportController(exports)).build();
    }

    @Test
    void createRequestUsesDomainSpecificHttpStatuses() throws Exception {
        when(createRequests.handle(any())).thenReturn(
                new CreateResponse("OK_NEW", "LE-000001", null),
                new CreateResponse("OK_EXISTING", "LE-000001", null),
                new CreateResponse("REJECTED", null, java.util.List.of("битый ИНН")));

        var request = post("/api/records/create-request")
                .contentType(MediaType.APPLICATION_JSON).content("{}");
        recordsMvc.perform(request).andExpect(status().isCreated());
        recordsMvc.perform(request).andExpect(status().isOk());
        recordsMvc.perform(request).andExpect(status().isUnprocessableEntity());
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
                .andExpect(jsonPath("$.version").value(2));

        doThrow(ApiException.conflict("запись уже archived: LE-000001"))
                .when(deactivations).handle(eq("legal_entity"), eq("LE-000001"), any());
        recordsMvc.perform(post("/api/records/legal_entity/LE-000001/deactivate")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isConflict());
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
    void metamodelResponsesUseSnakeCase() throws Exception {
        EntityRow entity = new EntityRow(1, "legal_entity", "Юридическое лицо", "flat", "LE", "active");
        AttributeRow attribute = new AttributeRow(1, "inn", "ИНН", "string", true, true, true,
                false, false, null, null, null, null, "{\"regex\":\"^\\\\d{10}$\"}", "none", null, false);
        when(metamodelService.describe("legal_entity")).thenReturn(Map.of(
                "entity", entity,
                "published", Map.of("version", 1, "attributes", List.of(attribute))));

        metamodelMvc.perform(get("/api/metamodel/entities/legal_entity"))
                .andExpect(status().isOk())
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
                .andExpect(status().isCreated());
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
