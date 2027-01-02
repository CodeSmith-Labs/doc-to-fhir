package io.codesmith.doc_to_fhir.controllers;

import io.codesmith.doc_to_fhir.config.TenantContextResolver;
import io.codesmith.doc_to_fhir.services.ExtractionService;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ExtractionControllerTest {

    private final ExtractionService extractionService = mock(ExtractionService.class);
    private final MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new ExtractionController(extractionService, new TenantContextResolver()))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void rejectsEmptyFile() throws Exception {
        MockMultipartFile empty = new MockMultipartFile("file", "empty.pdf", "application/pdf", new byte[0]);
        mockMvc.perform(multipart("/api/extractors/r4").file(empty))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").exists());
    }

    @Test
    void rejectsNonPdfEvenWithPdfExtension() throws Exception {
        MockMultipartFile fakePdf = new MockMultipartFile(
                "file", "fake.pdf", "application/pdf", "not a pdf".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/extractors/r4").file(fakePdf))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("Only PDF documents are supported."));
    }

    @Test
    void forwardsValidPdfToService() throws Exception {
        doReturn(ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body("{\"resourceType\":\"Bundle\"}"))
                .when(extractionService).extractDocument(any(), any());
        MockMultipartFile pdf = new MockMultipartFile(
                "file", "lab.pdf", "application/pdf", "%PDF-1.4\n%test".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/extractors/r4").file(pdf))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resourceType").value("Bundle"));
    }
}
