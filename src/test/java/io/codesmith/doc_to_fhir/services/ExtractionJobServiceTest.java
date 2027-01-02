package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.domain.AuditEventType;
import io.codesmith.doc_to_fhir.domain.ExtractionJob;
import io.codesmith.doc_to_fhir.domain.ExtractionPage;
import io.codesmith.doc_to_fhir.domain.JobStatus;
import io.codesmith.doc_to_fhir.domain.PageStatus;
import io.codesmith.doc_to_fhir.domain.ReviewAction;
import io.codesmith.doc_to_fhir.domain.TriageOutcome;
import io.codesmith.doc_to_fhir.dto.JobAcceptedResponse;
import io.codesmith.doc_to_fhir.dto.JobStatusResponse;
import io.codesmith.doc_to_fhir.dto.ReviewDecisionRequest;
import io.codesmith.doc_to_fhir.exceptions.ConflictException;
import io.codesmith.doc_to_fhir.observability.ExtractionMetrics;
import io.codesmith.doc_to_fhir.repositories.AuditEventRepository;
import io.codesmith.doc_to_fhir.repositories.ExtractionJobRepository;
import io.codesmith.doc_to_fhir.repositories.ExtractionPageRepository;
import io.codesmith.doc_to_fhir.services.storage.BlobStorageService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ExtractionJobServiceTest {

    private final ExtractionJobRepository jobRepo = mock(ExtractionJobRepository.class);
    private final ExtractionPageRepository pageRepo = mock(ExtractionPageRepository.class);
    private final AuditEventRepository auditEventRepo = mock(AuditEventRepository.class);
    private final BlobStorageService blobStorage = mock(BlobStorageService.class);
    private final AuditService auditService = mock(AuditService.class);
    private final AsyncExtractionDispatcher dispatcher = mock(AsyncExtractionDispatcher.class);
    private final ExtractionMetrics extractionMetrics = mock(ExtractionMetrics.class);
    private final ReviewCorrectionService reviewCorrectionService = mock(ReviewCorrectionService.class);
    private final OutboundDeliveryService outboundDeliveryService = mock(OutboundDeliveryService.class);
    private final ExtractionJobService service = new ExtractionJobService(
            jobRepo, pageRepo, auditEventRepo, blobStorage, auditService, dispatcher, extractionMetrics,
            reviewCorrectionService, outboundDeliveryService, JsonMapper.builder().build());

    @Test
    void returnsExistingJobOnTenantSha256DuplicateWithoutUploading() throws Exception {
        UUID existingId = UUID.randomUUID();
        ExtractionJob existing = new ExtractionJob();
        existing.setId(existingId);
        existing.setStatus(JobStatus.COMPLETED);

        when(jobRepo.findByTenantIdAndDocumentSha256(eq("tenant-1"), anyString()))
                .thenReturn(Optional.of(existing));

        MockMultipartFile file = new MockMultipartFile(
                "file", "lab.pdf", "application/pdf", "%PDF-1.4\nhello".getBytes(StandardCharsets.UTF_8));
        JobAcceptedResponse res = service.submitJob("tenant-1", file);

        assertEquals(existingId, res.jobId());
        assertTrue(res.duplicate());
        verifyNoInteractions(blobStorage);
        verifyNoInteractions(dispatcher);
        verify(auditService).record(eq(existingId), eq("tenant-1"), eq(AuditEventType.JOB_DUPLICATE_HIT), isNull(), anyMap());
    }

    @Test
    void retryResetsOnlyFailedPagesAndPreservesCompletedPages() {
        UUID jobId = UUID.randomUUID();
        ExtractionJob job = new ExtractionJob();
        job.setId(jobId);
        job.setTenantId("t1");
        job.setStatus(JobStatus.FAILED);
        job.setRetryCount(0);

        ExtractionPage completed = new ExtractionPage();
        completed.setPageNumber(1);
        completed.setStatus(PageStatus.COMPLETED);

        ExtractionPage failed = new ExtractionPage();
        failed.setPageNumber(2);
        failed.setStatus(PageStatus.FAILED);
        failed.setErrorMessage("timeout");
        failed.setDlqFlag(true);

        when(jobRepo.findByIdAndTenantId(jobId, "t1")).thenReturn(Optional.of(job));
        when(pageRepo.findByJobIdAndTenantIdOrderByPageNumberAsc(jobId, "t1")).thenReturn(List.of(completed, failed));

        JobAcceptedResponse res = service.retryJob("t1", jobId);

        assertEquals(JobStatus.PENDING, res.status());
        assertEquals(PageStatus.COMPLETED, completed.getStatus());
        assertEquals(PageStatus.PENDING, failed.getStatus());
        assertFalse(failed.isDlqFlag());
        assertEquals(1, job.getRetryCount());
        verify(pageRepo, never()).save(completed);
        verify(pageRepo).save(failed);
        verify(dispatcher).dispatch(jobId);
    }

    @Test
    void bundleThrowsConflictWhenNotValidatedYet() {
        UUID jobId = UUID.randomUUID();
        ExtractionJob job = new ExtractionJob();
        job.setId(jobId);
        job.setStatus(JobStatus.PROCESSING);
        when(jobRepo.findByIdAndTenantId(jobId, "t1")).thenReturn(Optional.of(job));

        assertThrows(ConflictException.class, () -> service.getValidatedBundle("t1", jobId));
    }

    @Test
    void reviewApproveTransitionsNeedsReviewToHumanApprovedAndRecordsAudit() {
        UUID jobId = UUID.randomUUID();
        ExtractionJob job = new ExtractionJob();
        job.setId(jobId);
        job.setTenantId("t1");
        job.setStatus(JobStatus.NEEDS_REVIEW);
        job.setTriageOutcome(TriageOutcome.NEEDS_REVIEW);
        when(jobRepo.findByIdAndTenantId(jobId, "t1")).thenReturn(Optional.of(job));

        JobStatusResponse res = service.reviewJob(
                "t1", jobId, new ReviewDecisionRequest(ReviewAction.APPROVE, "Verified uncoded lab", null), "dr.nair");

        assertEquals(JobStatus.COMPLETED, res.status());
        assertEquals(TriageOutcome.HUMAN_APPROVED, res.triageOutcome());
        verify(auditService).record(eq(jobId), eq("t1"), eq(AuditEventType.REVIEW_APPROVED), isNull(), anyMap());
        verify(extractionMetrics).recordReviewDecision("t1", TriageOutcome.HUMAN_APPROVED);
    }

    @Test
    void reviewRejectRequiresReasonAndRejectsNonReviewJobs() {
        UUID jobId = UUID.randomUUID();
        ExtractionJob job = new ExtractionJob();
        job.setId(jobId);
        job.setTenantId("t1");
        job.setStatus(JobStatus.NEEDS_REVIEW);
        job.setTriageOutcome(TriageOutcome.NEEDS_REVIEW);
        when(jobRepo.findByIdAndTenantId(jobId, "t1")).thenReturn(Optional.of(job));

        assertThrows(IllegalArgumentException.class, () -> service.reviewJob(
                "t1", jobId, new ReviewDecisionRequest(ReviewAction.REJECT, "   ", null), "dr.nair"));

        JobStatusResponse rejected = service.reviewJob(
                "t1", jobId, new ReviewDecisionRequest(ReviewAction.REJECT, "Corrupt lab values", null), "dr.nair");
        assertEquals(JobStatus.REJECTED, rejected.status());
        assertEquals(TriageOutcome.REJECTED, rejected.triageOutcome());
        verify(auditService).record(eq(jobId), eq("t1"), eq(AuditEventType.REVIEW_REJECTED), isNull(), anyMap());

        job.setStatus(JobStatus.COMPLETED);
        assertThrows(ConflictException.class, () -> service.reviewJob(
                "t1", jobId, new ReviewDecisionRequest(ReviewAction.APPROVE, "ok", null), "dr.nair"));
    }

    @Test
    void reviewApproveAppliesCorrectionsAndPersistsUpdatedBundle() {
        UUID jobId = UUID.randomUUID();
        ExtractionJob job = new ExtractionJob();
        job.setId(jobId);
        job.setTenantId("t1");
        job.setStatus(JobStatus.NEEDS_REVIEW);
        job.setTriageOutcome(TriageOutcome.NEEDS_REVIEW);
        job.setFhirBundleJson("{\"resourceType\":\"Bundle\"}");
        job.setValidationReportJson("{\"valid\":true,\"issues\":[\"[CLINICAL_WARNING] MISSING_MRN: missing\"]}");
        when(jobRepo.findByIdAndTenantId(jobId, "t1")).thenReturn(Optional.of(job));

        io.codesmith.doc_to_fhir.dto.ReviewCorrections corrections =
                new io.codesmith.doc_to_fhir.dto.ReviewCorrections("MRN-555", null, List.of());
        when(reviewCorrectionService.applyCorrections(anyString(), eq("t1"), eq("dr.nair"), eq(corrections), anyList()))
                .thenReturn(new ReviewCorrectionService.CorrectionOutcome(
                        "{\"resourceType\":\"Bundle\",\"id\":\"updated\"}", List.of(), true,
                        List.of("patient.mrn"),
                        List.of(new ReviewCorrectionService.FieldChange("patient.mrn", "Patient", null, "MRN-555"))));

        JobStatusResponse res = service.reviewJob(
                "t1", jobId,
                new ReviewDecisionRequest(ReviewAction.APPROVE, "Added MRN from chart", null, corrections),
                "dr.nair");

        assertEquals(JobStatus.COMPLETED, res.status());
        assertEquals(TriageOutcome.HUMAN_APPROVED, res.triageOutcome());
        assertTrue(res.validationIssues().isEmpty());
        assertTrue(job.getFhirBundleJson().contains("updated"));
        verify(auditService).record(eq(jobId), eq("t1"), eq(AuditEventType.REVIEW_APPROVED), isNull(),
                argThat(m -> m.containsKey("correctedFields") && m.containsKey("changes")));
    }
}
