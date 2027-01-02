package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.domain.*;
import io.codesmith.doc_to_fhir.dto.AuditEventResponse;
import io.codesmith.doc_to_fhir.dto.ExtractionPageResponse;
import io.codesmith.doc_to_fhir.dto.JobAcceptedResponse;
import io.codesmith.doc_to_fhir.dto.JobStatusResponse;
import io.codesmith.doc_to_fhir.dto.ReviewDecisionRequest;
import io.codesmith.doc_to_fhir.dto.ValidationReport;
import io.codesmith.doc_to_fhir.exceptions.ConflictException;
import io.codesmith.doc_to_fhir.exceptions.ResourceNotFoundException;
import io.codesmith.doc_to_fhir.observability.ExtractionMetrics;
import io.codesmith.doc_to_fhir.repositories.AuditEventRepository;
import io.codesmith.doc_to_fhir.repositories.ExtractionJobRepository;
import io.codesmith.doc_to_fhir.repositories.ExtractionPageRepository;
import io.codesmith.doc_to_fhir.services.storage.BlobStorageService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.util.*;

@Service
@RequiredArgsConstructor
@Slf4j
public class ExtractionJobService {

    private final ExtractionJobRepository jobRepository;
    private final ExtractionPageRepository pageRepository;
    private final AuditEventRepository auditEventRepository;
    private final BlobStorageService blobStorageService;
    private final AuditService auditService;
    private final AsyncExtractionDispatcher dispatcher;
    private final ExtractionMetrics extractionMetrics;
    private final ReviewCorrectionService reviewCorrectionService;
    private final OutboundDeliveryService outboundDeliveryService;
    private final JsonMapper jsonMapper;

    @Transactional
    public JobAcceptedResponse submitJob(String tenantId, MultipartFile file) throws IOException {
        Path tempPdf = Files.createTempFile("doc-to-fhir-upload-", ".pdf");
        String sha256;
        long sizeBytes;
        try {
            HashResult hashResult = copyToTempAndHash(file, tempPdf);
            sha256 = hashResult.sha256();
            sizeBytes = hashResult.sizeBytes();

            Optional<ExtractionJob> existing = jobRepository.findByTenantIdAndDocumentSha256(tenantId, sha256);
            if (existing.isPresent()) {
                ExtractionJob job = existing.get();
                auditService.record(job.getId(), tenantId, AuditEventType.JOB_DUPLICATE_HIT, null,
                        Map.of("sha256", sha256));
                extractionMetrics.recordJobSubmitted(tenantId, true);
                return new JobAcceptedResponse(job.getId(), job.getStatus(), true);
            }

            UUID jobId = UUID.randomUUID();
            String filename = sanitizeFilename(file.getOriginalFilename());
            String contentType = file.getContentType() == null || file.getContentType().isBlank()
                    ? "application/pdf" : file.getContentType();

            String objectKey = blobStorageService.putPdf(tenantId, jobId, filename, tempPdf, contentType);

            ExtractionJob job = new ExtractionJob();
            job.setId(jobId);
            job.setTenantId(tenantId);
            job.setDocumentSha256(sha256);
            job.setFilename(filename);
            job.setStatus(JobStatus.PENDING);
            job.setTotalPages(0);
            job.setCompletedPages(0);
            job.setRawPdfObjectKey(objectKey);
            job.setContentType(contentType);
            job.setFileSizeBytes(sizeBytes);
            job.setRetryCount(0);

            try {
                jobRepository.saveAndFlush(job);
            } catch (DataIntegrityViolationException race) {
                blobStorageService.deleteObject(objectKey);
                ExtractionJob winner = jobRepository.findByTenantIdAndDocumentSha256(tenantId, sha256)
                        .orElseThrow(() -> race);
                auditService.record(winner.getId(), tenantId, AuditEventType.JOB_DUPLICATE_HIT, null,
                        Map.of("sha256", sha256, "concurrent", true));
                extractionMetrics.recordJobSubmitted(tenantId, true);
                return new JobAcceptedResponse(winner.getId(), winner.getStatus(), true);
            }

            auditService.record(jobId, tenantId, AuditEventType.JOB_SUBMITTED, null,
                    Map.of("filename", filename, "sizeBytes", sizeBytes, "sha256", sha256));
            extractionMetrics.recordJobSubmitted(tenantId, false);

            dispatchAfterCommit(jobId);
            return new JobAcceptedResponse(jobId, JobStatus.PENDING, false);
        } finally {
            try {
                Files.deleteIfExists(tempPdf);
            } catch (IOException ex) {
                log.warn("Failed to remove temp upload file {}: {}", tempPdf, ex.getMessage());
            }
        }
    }

    @Transactional(readOnly = true)
    public List<JobStatusResponse> listJobs(String tenantId) {
        return jobRepository.findTop50ByTenantIdOrderByCreatedAtDesc(tenantId).stream()
                .map(this::toStatusResponse)
                .toList();
    }

    @Transactional(readOnly = true)
    public JobStatusResponse getStatus(String tenantId, UUID jobId) {
        return toStatusResponse(findScopedJob(tenantId, jobId));
    }

    @Transactional(readOnly = true)
    public List<ExtractionPageResponse> getPages(String tenantId, UUID jobId) {
        findScopedJob(tenantId, jobId);
        return pageRepository.findByJobIdAndTenantIdOrderByPageNumberAsc(jobId, tenantId).stream()
                .map(p -> new ExtractionPageResponse(
                        p.getPageNumber(),
                        p.getStatus(),
                        p.getConfidence(),
                        p.getRetryCount(),
                        p.getLatencyMs(),
                        p.isDlqFlag(),
                        p.getErrorMessage(),
                        p.getImageObjectKey() != null && !p.getImageObjectKey().isBlank(),
                        p.getUpdatedAt()
                ))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<AuditEventResponse> getEvents(String tenantId, UUID jobId) {
        findScopedJob(tenantId, jobId);
        return auditEventRepository.findByJobIdAndTenantIdOrderByCreatedAtAsc(jobId, tenantId).stream()
                .map(e -> new AuditEventResponse(
                        e.getId(),
                        e.getEventType(),
                        e.getPageNumber(),
                        parseDetails(e.getDetailsJson()),
                        e.getCreatedAt()
                ))
                .toList();
    }

    private JobStatusResponse toStatusResponse(ExtractionJob job) {
        return new JobStatusResponse(
                job.getId(),
                job.getTenantId(),
                job.getFilename(),
                job.getStatus(),
                job.getCompletedPages(),
                job.getTotalPages(),
                job.getTriageOutcome(),
                job.getConfidence(),
                parseWarnings(job.getWarningsJson()),
                parseIssues(job.getValidationReportJson()),
                job.getErrorMessage(),
                job.getDlqReason(),
                job.getRetryCount(),
                job.getCreatedAt(),
                job.getUpdatedAt()
        );
    }

    @Transactional(readOnly = true)
    public String getValidatedBundle(String tenantId, UUID jobId) {
        ExtractionJob job = findScopedJob(tenantId, jobId);
        if (job.getFhirBundleJson() == null || job.getFhirBundleJson().isBlank()) {
            throw new ConflictException(
                    "No validated FHIR bundle available yet for job %s (status=%s).".formatted(jobId, job.getStatus()));
        }
        return job.getFhirBundleJson();
    }

    @Transactional
    public JobAcceptedResponse retryJob(String tenantId, UUID jobId) {
        ExtractionJob job = findScopedJob(tenantId, jobId);
        if (job.getStatus() == JobStatus.PROCESSING) {
            throw new ConflictException("Job %s is currently processing.".formatted(jobId));
        }

        List<ExtractionPage> pages = pageRepository.findByJobIdAndTenantIdOrderByPageNumberAsc(jobId, tenantId);
        long resumablePages = pages.stream()
                .filter(p -> p.getStatus() == PageStatus.FAILED || p.getStatus() == PageStatus.PENDING)
                .count();

        if (!pages.isEmpty() && resumablePages == 0) {
            throw new ConflictException("All pages for job %s are already completed; nothing to retry.".formatted(jobId));
        }

        for (ExtractionPage page : pages) {
            if (page.getStatus() == PageStatus.FAILED) {
                page.setStatus(PageStatus.PENDING);
                page.setErrorMessage(null);
                page.setDlqFlag(false);
                pageRepository.save(page);
            }
        }

        job.setStatus(JobStatus.PENDING);
        job.setRetryCount(job.getRetryCount() + 1);
        job.setErrorMessage(null);
        job.setDlqReason(null);
        job.setTriageOutcome(null);
        jobRepository.save(job);

        auditService.record(jobId, tenantId, AuditEventType.JOB_RETRY_REQUESTED, null,
                Map.of("retryCount", job.getRetryCount(), "resumablePages", resumablePages));
        extractionMetrics.recordJobRetry(tenantId);

        dispatchAfterCommit(jobId);
        return new JobAcceptedResponse(jobId, JobStatus.PENDING, false);
    }

    @Transactional
    public JobStatusResponse reviewJob(String tenantId,
                                       UUID jobId,
                                       ReviewDecisionRequest request,
                                       String reviewer) {
        ExtractionJob job = findScopedJob(tenantId, jobId);
        if (job.getStatus() != JobStatus.NEEDS_REVIEW) {
            throw new ConflictException(
                    "Only NEEDS_REVIEW jobs can be reviewed (job=%s, status=%s).".formatted(jobId, job.getStatus()));
        }

        String note = request.note() == null ? "" : request.note().trim();
        if (request.action() == ReviewAction.REJECT && note.isEmpty()) {
            throw new IllegalArgumentException("A reason note is required when rejecting a job.");
        }

        TriageOutcome previousOutcome = job.getTriageOutcome();
        AuditEventType eventType;
        List<String> updatedFields = List.of();
        List<ReviewCorrectionService.FieldChange> changes = List.of();
        if (request.action() == ReviewAction.APPROVE) {
            if (request.corrections() != null && request.corrections().hasAny()) {
                List<String> existingIssues = parseIssues(job.getValidationReportJson());
                ReviewCorrectionService.CorrectionOutcome outcome = reviewCorrectionService.applyCorrections(
                        job.getFhirBundleJson(), tenantId, reviewer, request.corrections(), existingIssues);
                job.setFhirBundleJson(outcome.updatedBundleJson());
                job.setValidationReportJson(jsonMapper.writeValueAsString(
                        new ValidationReport(outcome.valid(), outcome.remainingIssues())));
                updatedFields = outcome.updatedFields();
                changes = outcome.changes();
            }
            job.setStatus(JobStatus.COMPLETED);
            job.setTriageOutcome(TriageOutcome.HUMAN_APPROVED);
            eventType = AuditEventType.REVIEW_APPROVED;
        } else {
            job.setStatus(JobStatus.REJECTED);
            job.setTriageOutcome(TriageOutcome.REJECTED);
            eventType = AuditEventType.REVIEW_REJECTED;
        }
        jobRepository.save(job);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("reviewer", reviewer);
        details.put("previousOutcome", previousOutcome == null ? null : previousOutcome.name());
        details.put("newOutcome", job.getTriageOutcome().name());
        if (!updatedFields.isEmpty()) {
            details.put("correctedFields", updatedFields);
        }
        if (!changes.isEmpty()) {
            details.put("changes", changes);
        }
        if (!note.isEmpty()) {
            details.put("note", note);
        }
        auditService.record(jobId, tenantId, eventType, null, details);
        extractionMetrics.recordReviewDecision(tenantId, job.getTriageOutcome());
        log.info("Review decision recorded jobId={} tenantId={} action={} outcome={}",
                jobId, tenantId, request.action(), job.getTriageOutcome());

        if (job.getTriageOutcome() == TriageOutcome.HUMAN_APPROVED) {
            outboundDeliveryService.deliverIfApproved(job);
        }

        return toStatusResponse(job);
    }

    @Transactional(readOnly = true)
    public byte[] getPageImageBytes(String tenantId, UUID jobId, int pageNumber) throws IOException {
        findScopedJob(tenantId, jobId);
        ExtractionPage page = pageRepository.findByJobIdAndPageNumberAndTenantId(jobId, pageNumber, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException(
                        "Page %d not found for job %s".formatted(pageNumber, jobId)));
        if (page.getImageObjectKey() == null || page.getImageObjectKey().isBlank()) {
            throw new ResourceNotFoundException(
                    "Rendered image not available for job %s page %d".formatted(jobId, pageNumber));
        }
        return blobStorageService.getObjectBytes(page.getImageObjectKey());
    }

    private ExtractionJob findScopedJob(String tenantId, UUID jobId) {
        return jobRepository.findByIdAndTenantId(jobId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Extraction job not found: " + jobId));
    }

    private void dispatchAfterCommit(UUID jobId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatcher.dispatch(jobId);
                }
            });
        } else {
            dispatcher.dispatch(jobId);
        }
    }

    private HashResult copyToTempAndHash(MultipartFile file, Path tempPdf) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long total = 0L;
            byte[] buffer = new byte[8192];
            try (InputStream in = new DigestInputStream(file.getInputStream(), digest);
                 OutputStream out = Files.newOutputStream(tempPdf)) {
                int read;
                while ((read = in.read(buffer)) != -1) {
                    out.write(buffer, 0, read);
                    total += read;
                }
            }
            return new HashResult(HexFormat.of().formatHex(digest.digest()), total);
        } catch (IOException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to compute SHA-256 digest", ex);
        }
    }

    private String sanitizeFilename(String filename) {
        if (filename == null || filename.isBlank()) {
            return "document.pdf";
        }
        String base = Path.of(filename).getFileName().toString();
        return base.length() > 255 ? base.substring(base.length() - 255) : base;
    }

    private List<String> parseWarnings(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return jsonMapper.readValue(json, new TypeReference<List<String>>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    private List<String> parseIssues(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            ValidationReport report = jsonMapper.readValue(json, ValidationReport.class);
            return report == null || report.issues() == null ? List.of() : report.issues();
        } catch (Exception ex) {
            return List.of();
        }
    }

    private Map<String, Object> parseDetails(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return jsonMapper.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private record HashResult(String sha256, long sizeBytes) {}
}
