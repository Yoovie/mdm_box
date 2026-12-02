package io.mdmbox;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.mdmbox.common.ApiException;
import io.mdmbox.metamodel.api.MetamodelController;
import io.mdmbox.metamodel.service.MetamodelService;
import io.mdmbox.metamodel.store.MetamodelRepository;
import io.mdmbox.records.api.RecordController;
import io.mdmbox.records.service.CreateRequestService;
import io.mdmbox.records.service.CreateRequestService.CreateResponse;
import io.mdmbox.records.service.UpdateRecordService;
import io.mdmbox.records.store.RecordRepository;

class ApiContractTest {

    private CreateRequestService createRequests;
    private UpdateRecordService updateRecords;
    private MetamodelRepository metamodelRepository;
    private MetamodelService metamodelService;
    private MockMvc recordsMvc;
    private MockMvc metamodelMvc;

    @BeforeEach
    void setUp() {
        createRequests = mock(CreateRequestService.class);
        updateRecords = mock(UpdateRecordService.class);
        metamodelRepository = mock(MetamodelRepository.class);
        metamodelService = mock(MetamodelService.class);
        ObjectMapper mapper = new ObjectMapper();
        recordsMvc = MockMvcBuilders.standaloneSetup(new RecordController(
                createRequests, updateRecords, mock(RecordRepository.class),
                metamodelRepository, mapper)).build();
        metamodelMvc = MockMvcBuilders.standaloneSetup(
                new MetamodelController(metamodelService, mapper)).build();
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
    void missingRecordIs404AndMalformedAsOfIs400() throws Exception {
        when(metamodelRepository.findEntityByCode("legal_entity")).thenReturn(Optional.empty());
        recordsMvc.perform(get("/api/records/legal_entity/LE-000001"))
                .andExpect(status().isNotFound());
        recordsMvc.perform(get("/api/records/legal_entity/LE-000001")
                        .param("asOf", "not-a-date"))
                .andExpect(status().isBadRequest());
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
}
