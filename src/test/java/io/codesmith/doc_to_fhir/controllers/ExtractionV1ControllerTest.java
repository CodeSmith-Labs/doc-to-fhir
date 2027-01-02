package io.codesmith.doc_to_fhir.controllers;

import io.codesmith.doc_to_fhir.config.TenantContextResolver;
import io.codesmith.doc_to_fhir.domain.AuditEventType;
import io.codesmith.doc_to_fhir.domain.JobStatus;
import io.codesmith.doc_to_fhir.domain.PageStatus;
import io.codesmith.doc_to_fhir.domain.TriageOutcome;
import io.codesmith.doc_to_fhir.dto.AuditEventResponse;
import io.codesmith.doc_to_fhir.dto.ExtractionPageResponse;
import io.codesmith.doc_to_fhir.dto.JobAcceptedResponse;
import io.codesmith.doc_to_fhir.dto.JobStatusResponse;
import io.codesmith.doc_to_fhir.exceptions.ConflictException;
import io.codesmith.doc_to_fhir.exceptions.ResourceNotFoundException;
import io.codesmith.doc_to_fhir.services.ExtractionEventStreamService;
import io.codesmith.doc_to_fhir.services.ExtractionJobService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ExtractionV1ControllerTest {

    private final ExtractionJobService jobService = mock(ExtractionJobService.class);
    private final ExtractionEventStreamService eventStreamService = mock(ExtractionEventStreamService.class);
    private final MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new ExtractionV1Controller(jobService, eventStreamService, new TenantContextResolver()))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void submitReturns202ForNewJobAnd200ForDuplicate() throws Exception {
        UUID jobId = UUID.randomUUID();
        MockMultipartFile pdf = new MockMultipartFile(
                "file", "lab.pdf", "application/pdf", "%PDF-1.4\ntest".getBytes(StandardCharsets.UTF_8));

        when(jobService.submitJob(eq("tenant-a"), any()))
                .thenReturn(new JobAcceptedResponse(jobId, JobStatus.PENDING, false))
                .thenReturn(new JobAcceptedResponse(jobId, JobStatus.COMPLETED, true));

        mockMvc.perform(multipart("/api/v1/extractions").file(pdf).header("X-Tenant-Id", "tenant-a"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.jobId").value(jobId.toString()))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.duplicate").value(false));

        mockMvc.perform(multipart("/api/v1/extractions").file(pdf).header("X-Tenant-Id", "tenant-a"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobId").value(jobId.toString()))
                .andExpect(jsonPath("$.duplicate").value(true));
    }

    @Test
    void rejectsInvalidTenantOrNonPdf() throws Exception {
        MockMultipartFile pdf = new MockMultipartFile(
                "file", "lab.pdf", "application/pdf", "%PDF-1.4\ntest".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/v1/extractions").file(pdf).header("X-Tenant-Id", "bad tenant!"))
                .andExpect(status().isBadRequest());

        MockMultipartFile fake = new MockMultipartFile(
                "file", "lab.pdf", "application/pdf", "not-pdf".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/v1/extractions").file(fake))
                .andExpect(status().isBadRequest());
    }

    @Test
    void getStatusBundleAndRetryEndpoints() throws Exception {
        UUID jobId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        when(jobService.getStatus("default", jobId))
                .thenReturn(new JobStatusResponse(
                        jobId, "default", "lab.pdf", JobStatus.COMPLETED,
                        2, 2, TriageOutcome.AUTO_APPROVED, 0.95,
                        List.of(), List.of(), null, null, 0, now, now));
        when(jobService.getValidatedBundle("default", jobId))
                .thenReturn("{\"resourceType\":\"Bundle\"}");
        when(jobService.retryJob("default", jobId))
                .thenReturn(new JobAcceptedResponse(jobId, JobStatus.PENDING, false));

        mockMvc.perform(get("/api/v1/extractions/{id}", jobId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.completedPages").value(2))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.triageOutcome").value("AUTO_APPROVED"));

        mockMvc.perform(get("/api/v1/extractions/{id}/bundle", jobId))
                .andExpect(status().isOk())
                .andExpect(content().contentType("application/fhir+json"))
                .andExpect(jsonPath("$.resourceType").value("Bundle"));

        mockMvc.perform(post("/api/v1/extractions/{id}/retry", jobId))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void mapsNotFoundAndConflictErrors() throws Exception {
        UUID missing = UUID.randomUUID();
        UUID notReady = UUID.randomUUID();
        when(jobService.getStatus("default", missing)).thenThrow(new ResourceNotFoundException("Not found"));
        when(jobService.getValidatedBundle("default", notReady)).thenThrow(new ConflictException("Not ready"));

        mockMvc.perform(get("/api/v1/extractions/{id}", missing))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/extractions/{id}/bundle", notReady))
                .andExpect(status().isConflict());
    }

    @Test
    void listsJobsPagesAndAuditEvents() throws Exception {
        UUID jobId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        when(jobService.listJobs("default")).thenReturn(List.of(
                new JobStatusResponse(
                        jobId, "default", "lab.pdf", JobStatus.PROCESSING,
                        1, 2, null, null, List.of(), List.of(), null, null, 0, now, now)
        ));
        when(jobService.getPages("default", jobId)).thenReturn(List.of(
                new ExtractionPageResponse(1, PageStatus.COMPLETED, 0.94, 0, 1250L, false, null, true, now),
                new ExtractionPageResponse(2, PageStatus.PENDING, null, 0, null, false, null, false, now)
        ));
        when(jobService.getEvents("default", jobId)).thenReturn(List.of(
                new AuditEventResponse(UUID.randomUUID(), AuditEventType.JOB_SUBMITTED, null, Map.of("filename", "lab.pdf"), now)
        ));

        mockMvc.perform(get("/api/v1/extractions"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].jobId").value(jobId.toString()))
                .andExpect(jsonPath("$[0].completedPages").value(1));

        mockMvc.perform(get("/api/v1/extractions/{id}/pages", jobId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("COMPLETED"))
                .andExpect(jsonPath("$[0].hasRenderedImage").value(true))
                .andExpect(jsonPath("$[1].pageNumber").value(2));

        mockMvc.perform(get("/api/v1/extractions/{id}/events", jobId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].eventType").value("JOB_SUBMITTED"));
    }

    @Test
    void reviewsJobAndServesPrivatePageImage() throws Exception {
        UUID jobId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        when(jobService.reviewJob(eq("default"), eq(jobId), any(), eq("local-reviewer")))
                .thenReturn(new JobStatusResponse(
                        jobId, "default", "lab.pdf", JobStatus.COMPLETED,
                        2, 2, TriageOutcome.HUMAN_APPROVED, 0.99,
                        List.of(), List.of(), null, null, 0, now, now));
        byte[] png = new byte[]{(byte) 0x89, 'P', 'N', 'G'};
        when(jobService.getPageImageBytes("default", jobId, 1)).thenReturn(png);

        mockMvc.perform(post("/api/v1/extractions/{id}/review", jobId)
                        .contentType("application/json")
                        .content("{\"action\":\"APPROVE\",\"note\":\"Reviewed uncoded tests\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.triageOutcome").value("HUMAN_APPROVED"));

        mockMvc.perform(get("/api/v1/extractions/{id}/pages/{page}/image", jobId, 1))
                .andExpect(status().isOk())
                .andExpect(content().contentType("image/png"))
                .andExpect(header().string("Cache-Control", "no-store, private"))
                .andExpect(content().bytes(png));
    }
}
