package io.codesmith.doc_to_fhir.services;

import ca.uhn.fhir.context.FhirContext;
import io.codesmith.doc_to_fhir.config.ExtractionProperties;
import io.codesmith.doc_to_fhir.domain.*;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import io.codesmith.doc_to_fhir.dto.ExtractionProvenance;
import io.codesmith.doc_to_fhir.dto.ValidationReport;
import io.codesmith.doc_to_fhir.exceptions.PoisonPillDocumentException;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.codesmith.doc_to_fhir.repositories.ExtractionJobRepository;
import io.codesmith.doc_to_fhir.repositories.ExtractionPageRepository;
import io.codesmith.doc_to_fhir.services.storage.BlobStorageService;
import io.codesmith.doc_to_fhir.utils.ClinicalMergeService;
import io.codesmith.doc_to_fhir.utils.ExtractionJsonParser;
import io.codesmith.doc_to_fhir.utils.PdfImageRenderer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hl7.fhir.r4.model.Bundle;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.MimeTypeUtils;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

@Service
@RequiredArgsConstructor
@Slf4j
public class AsyncExtractionWorker {

    private final ExtractionJobRepository jobRepository;
    private final ExtractionPageRepository pageRepository;
    private final BlobStorageService blobStorageService;
    private final OllamaVisionGateway ollamaVisionGateway;
    private final ExtractionJsonParser extractionJsonParser;
    private final ClinicalMapperService clinicalMapperService;
    private final FhirValidationService fhirValidationService;
    private final FhirContext fhirContext;
    private final AuditService auditService;
    private final DeadLetterPublisher deadLetterPublisher;
    private final ExtractionProperties extractionProperties;
    private final TransactionTemplate transactionTemplate;
    private final JsonMapper jsonMapper;
    private final ExecutorService extractionTaskExecutor;

    @Value("${spring.ai.ollama.chat.model:unknown}")
    private String modelName;

    public void processJob(UUID jobId) {
        JobSnapshot job = claimPendingJob(jobId);
        if (job == null) {
            return;
        }

        auditService.record(job.id(), job.tenantId(), AuditEventType.JOB_STARTED, null,
                Map.of("filename", job.filename()));

        Path tempPdf = null;
        try {
            tempPdf = Files.createTempFile("doc-to-fhir-", ".pdf");
            blobStorageService.downloadToFile(job.rawPdfObjectKey(), tempPdf);

            int totalPages = resolveTotalPages(tempPdf);
            List<ExtractionPage> pages = ensurePageRows(job.id(), totalPages);

            Map<Integer, ClinicalExtractionResult> completedResults = new TreeMap<>();
            List<ExtractionPage> pendingPages = new ArrayList<>();
            for (ExtractionPage page : pages) {
                if (page.getStatus() == PageStatus.COMPLETED && page.getParsedJson() != null) {
                    completedResults.put(page.getPageNumber(), deserializeResult(page.getParsedJson()));
                } else {
                    pendingPages.add(page);
                }
            }

            if (pendingPages.isEmpty()) {
                finalizeJob(job, new ArrayList<>(completedResults.values()));
                return;
            }

            // Ensure page 1 runs first if not already completed so headerContext is available for pages 2..N
            ExtractionPage page1Pending = pendingPages.stream()
                    .filter(p -> p.getPageNumber() == 1)
                    .findFirst()
                    .orElse(null);

            final Path pdfForRendering = tempPdf;
            boolean anyFailed = false;
            boolean anyPageDlq = false;

            if (page1Pending != null) {
                PageOutcome outcome = processSinglePage(job, page1Pending, totalPages, "", pdfForRendering);
                pendingPages.remove(page1Pending);
                if (outcome.success()) {
                    completedResults.put(1, outcome.result());
                } else {
                    anyFailed = true;
                    anyPageDlq = outcome.dlq();
                }
            }

            String headerContext = buildHeaderContext(completedResults.get(1));

            if (!pendingPages.isEmpty()) {
                List<Future<PageOutcome>> futures = pendingPages.stream()
                        .map(page -> extractionTaskExecutor.submit(
                                () -> processSinglePage(job, page, totalPages, headerContext, pdfForRendering)))
                        .toList();

                for (int i = 0; i < futures.size(); i++) {
                    ExtractionPage page = pendingPages.get(i);
                    try {
                        PageOutcome outcome = futures.get(i).get();
                        if (outcome.success()) {
                            completedResults.put(page.getPageNumber(), outcome.result());
                        } else {
                            anyFailed = true;
                            if (outcome.dlq()) {
                                anyPageDlq = true;
                            }
                        }
                    } catch (InterruptedException ex) {
                        futures.forEach(f -> f.cancel(true));
                        Thread.currentThread().interrupt();
                        markJobFailed(job, "Async worker interrupted", false);
                        return;
                    } catch (Exception ex) {
                        log.error("Page {} execution crashed for jobId={}", page.getPageNumber(), job.id(), ex);
                        anyFailed = true;
                        boolean dlq = recordPageFailure(job, page.getId(), page.getPageNumber(), ex.getMessage(), false);
                        if (dlq) {
                            anyPageDlq = true;
                        }
                    }
                }
            }

            if (anyFailed || completedResults.size() < totalPages) {
                String message = "Extraction incomplete: %d of %d pages completed."
                        .formatted(completedResults.size(), totalPages);
                markJobFailed(job, message, anyPageDlq);
                return;
            }

            finalizeJob(job, new ArrayList<>(completedResults.values()));

        } catch (PoisonPillDocumentException ex) {
            markJobFailed(job, ex.getMessage(), true);
        } catch (Exception ex) {
            log.error("Job {} failed unexpectedly", job.id(), ex);
            markJobFailed(job, ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage(), false);
        } finally {
            if (tempPdf != null) {
                try {
                    Files.deleteIfExists(tempPdf);
                } catch (IOException ex) {
                    log.warn("Failed to delete temp PDF {}: {}", tempPdf, ex.getMessage());
                }
            }
        }
    }

    private JobSnapshot claimPendingJob(UUID jobId) {
        return transactionTemplate.execute(status -> {
            int updated = jobRepository.transitionStatus(
                    jobId, JobStatus.PENDING, JobStatus.PROCESSING, OffsetDateTime.now());
            if (updated == 0) {
                log.info("Skipping jobId={} (not in PENDING state)", jobId);
                return null;
            }
            ExtractionJob job = jobRepository.findById(jobId).orElse(null);
            if (job == null) {
                return null;
            }
            return new JobSnapshot(job.getId(), job.getTenantId(), job.getFilename(),
                    job.getRawPdfObjectKey(), job.getDocumentSha256());
        });
    }

    private int resolveTotalPages(Path tempPdf) {
        try {
            int totalPages = PdfImageRenderer.getPageCount(tempPdf);
            if (totalPages <= 0) {
                throw new PoisonPillDocumentException("PDF contains no pages.");
            }
            return totalPages;
        } catch (PoisonPillDocumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new PoisonPillDocumentException("Corrupt, unreadable, or password-protected PDF: " + ex.getMessage(), ex);
        }
    }

    private List<ExtractionPage> ensurePageRows(UUID jobId, int totalPages) {
        return transactionTemplate.execute(status -> {
            List<ExtractionPage> existing = pageRepository.findByJobIdOrderByPageNumberAsc(jobId);
            if (!existing.isEmpty()) {
                return existing;
            }
            ExtractionJob job = jobRepository.findById(jobId).orElseThrow();
            job.setTotalPages(totalPages);
            job.setCompletedPages(0);
            jobRepository.save(job);

            List<ExtractionPage> created = new ArrayList<>(totalPages);
            for (int p = 1; p <= totalPages; p++) {
                ExtractionPage page = new ExtractionPage();
                page.setJobId(jobId);
                page.setPageNumber(p);
                page.setStatus(PageStatus.PENDING);
                page.setRetryCount(0);
                page.setDlqFlag(false);
                created.add(page);
            }
            return pageRepository.saveAll(created);
        });
    }

    private PageOutcome processSinglePage(JobSnapshot job,
                                          ExtractionPage page,
                                          int totalPages,
                                          String headerContext,
                                          Path tempPdf) {
        long startNanos = System.nanoTime();
        try {
            String imageKey = page.getImageObjectKey();
            byte[] pngBytes;
            if (imageKey != null && !imageKey.isBlank()) {
                pngBytes = blobStorageService.getObjectBytes(imageKey);
            } else {
                pngBytes = PdfImageRenderer.renderPageAsPngBytes(tempPdf, page.getPageNumber());
                imageKey = blobStorageService.putPagePng(job.tenantId(), job.id(), page.getPageNumber(), pngBytes);
                savePageImageKey(page.getId(), imageKey);
            }

            Resource pageResource = new ByteArrayResource(pngBytes) {
                @Override
                public String getFilename() {
                    return "page-" + page.getPageNumber() + ".png";
                }
            };

            String rawJson = ollamaVisionGateway.extractPage(
                    page.getPageNumber(),
                    totalPages,
                    job.filename(),
                    headerContext,
                    MimeTypeUtils.IMAGE_PNG,
                    pageResource
            );

            ClinicalExtractionResult parsed = extractionJsonParser.parse(rawJson, page.getPageNumber());
            long latencyMs = (System.nanoTime() - startNanos) / 1_000_000L;
            String parsedJson = jsonMapper.writeValueAsString(parsed);

            recordPageCompleted(job, page.getId(), page.getPageNumber(), imageKey, rawJson, parsedJson,
                    parsed.confidence(), latencyMs);
            return new PageOutcome(true, false, parsed);

        } catch (PoisonPillDocumentException ex) {
            boolean dlq = recordPageFailure(job, page.getId(), page.getPageNumber(), ex.getMessage(), true, true);
            return new PageOutcome(false, dlq, null);
        } catch (BulkheadFullException | CallNotPermittedException ex) {
            log.warn("Page {} deferred by resilience guard for jobId={}: {}", page.getPageNumber(), job.id(), ex.getMessage());
            recordPageFailure(job, page.getId(), page.getPageNumber(), ex.getMessage(), false, false);
            return new PageOutcome(false, false, null);
        } catch (Exception ex) {
            log.warn("Page {} failed for jobId={}: {}", page.getPageNumber(), job.id(), ex.getMessage());
            boolean dlq = recordPageFailure(job, page.getId(), page.getPageNumber(),
                    ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage(), false, true);
            return new PageOutcome(false, dlq, null);
        }
    }

    private void savePageImageKey(UUID pageId, String imageKey) {
        transactionTemplate.executeWithoutResult(status -> pageRepository.findById(pageId).ifPresent(p -> {
            p.setImageObjectKey(imageKey);
            pageRepository.save(p);
        }));
    }

    private void recordPageCompleted(JobSnapshot job,
                                     UUID pageId,
                                     int pageNumber,
                                     String imageKey,
                                     String rawJson,
                                     String parsedJson,
                                     double confidence,
                                     long latencyMs) {
        transactionTemplate.executeWithoutResult(status -> {
            ExtractionPage page = pageRepository.findById(pageId).orElseThrow();
            page.setImageObjectKey(imageKey);
            page.setStatus(PageStatus.COMPLETED);
            page.setRawLlmResponse(rawJson);
            page.setParsedJson(parsedJson);
            page.setConfidence(confidence);
            page.setLatencyMs(latencyMs);
            page.setErrorMessage(null);
            page.setDlqFlag(false);
            pageRepository.save(page);

            int completed = pageRepository.countByJobIdAndStatus(job.id(), PageStatus.COMPLETED);
            jobRepository.findById(job.id()).ifPresent(j -> {
                j.setCompletedPages(completed);
                jobRepository.save(j);
            });
        });

        auditService.record(job.id(), job.tenantId(), AuditEventType.PAGE_COMPLETED, pageNumber,
                Map.of("latencyMs", latencyMs, "confidence", confidence));
    }

    private boolean recordPageFailure(JobSnapshot job,
                                      UUID pageId,
                                      int pageNumber,
                                      String errorMessage,
                                      boolean forceDlq) {
        return recordPageFailure(job, pageId, pageNumber, errorMessage, forceDlq, true);
    }

    private boolean recordPageFailure(JobSnapshot job,
                                      UUID pageId,
                                      int pageNumber,
                                      String errorMessage,
                                      boolean forceDlq,
                                      boolean countTowardDlq) {
        Boolean routedToDlq = transactionTemplate.execute(status -> {
            ExtractionPage page = pageRepository.findById(pageId).orElseThrow();
            int attempts = countTowardDlq ? page.getRetryCount() + 1 : page.getRetryCount();
            boolean dlq = forceDlq || (countTowardDlq && attempts >= extractionProperties.getMaxPageRetries());
            page.setStatus(PageStatus.FAILED);
            page.setRetryCount(attempts);
            page.setErrorMessage(errorMessage);
            page.setDlqFlag(dlq);
            pageRepository.save(page);
            return dlq;
        });

        boolean dlq = Boolean.TRUE.equals(routedToDlq);
        auditService.record(job.id(), job.tenantId(), AuditEventType.PAGE_FAILED, pageNumber,
                Map.of("error", errorMessage == null ? "unknown" : errorMessage, "dlq", dlq));
        if (dlq) {
            deadLetterPublisher.publish(job.id(), job.tenantId(), pageNumber, errorMessage);
        }
        return dlq;
    }

    private void finalizeJob(JobSnapshot job, List<ClinicalExtractionResult> pageResults) throws Exception {
        ClinicalExtractionResult merged = ClinicalMergeService.merge(pageResults);
        ExtractionProvenance provenance = new ExtractionProvenance(
                job.documentSha256(),
                job.filename(),
                modelName,
                Instant.now()
        );
        Bundle bundle = clinicalMapperService.toFhirBundle(merged, provenance);
        ValidationReport report = fhirValidationService.validate(bundle);

        boolean needsReview = !report.valid()
                || !merged.warnings().isEmpty()
                || merged.confidence() < extractionProperties.getAutoApproveConfidence();

        JobStatus finalStatus = needsReview ? JobStatus.NEEDS_REVIEW : JobStatus.COMPLETED;
        TriageOutcome triage = needsReview ? TriageOutcome.NEEDS_REVIEW : TriageOutcome.AUTO_APPROVED;
        String bundleJson = report.valid()
                ? fhirContext.newJsonParser().setPrettyPrint(true).encodeResourceToString(bundle)
                : null;
        String reportJson = jsonMapper.writeValueAsString(report);
        String warningsJson = jsonMapper.writeValueAsString(merged.warnings());

        transactionTemplate.executeWithoutResult(status -> {
            ExtractionJob entity = jobRepository.findById(job.id()).orElseThrow();
            entity.setStatus(finalStatus);
            entity.setTriageOutcome(triage);
            entity.setConfidence(merged.confidence());
            entity.setWarningsJson(warningsJson);
            entity.setValidationReportJson(reportJson);
            entity.setFhirBundleJson(bundleJson);
            entity.setCompletedPages(pageResults.size());
            entity.setErrorMessage(null);
            entity.setDlqReason(null);
            jobRepository.save(entity);
        });

        AuditEventType eventType = needsReview ? AuditEventType.JOB_NEEDS_REVIEW : AuditEventType.JOB_COMPLETED;
        auditService.record(job.id(), job.tenantId(), eventType, null,
                Map.of("valid", report.valid(), "confidence", merged.confidence(), "issuesCount", report.issues().size()));
    }

    private void markJobFailed(JobSnapshot job, String reason, boolean dlq) {
        transactionTemplate.executeWithoutResult(status -> jobRepository.findById(job.id()).ifPresent(entity -> {
            entity.setStatus(JobStatus.FAILED);
            entity.setErrorMessage(reason);
            if (dlq) {
                entity.setTriageOutcome(TriageOutcome.FAILED_DLQ);
                entity.setDlqReason(reason);
            }
            jobRepository.save(entity);
        }));

        auditService.record(job.id(), job.tenantId(), AuditEventType.JOB_FAILED, null,
                Map.of("error", reason == null ? "unknown" : reason, "dlq", dlq));
        if (dlq) {
            deadLetterPublisher.publish(job.id(), job.tenantId(), null, reason);
        }
    }

    private ClinicalExtractionResult deserializeResult(String json) {
        try {
            return jsonMapper.readValue(json, ClinicalExtractionResult.class);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to deserialize persisted page result", ex);
        }
    }

    private String buildHeaderContext(ClinicalExtractionResult page1) {
        if (page1 == null || page1.patient() == null) {
            return "";
        }
        return "Context from page 1 (use only for continuity; do not re-emit unless visible on this page): patient=%s, dob=%s, doc_type=%s.".formatted(
                page1.patient().fullName(),
                page1.patient().dob(),
                page1.documentType());
    }

    private record JobSnapshot(UUID id, String tenantId, String filename, String rawPdfObjectKey, String documentSha256) {}

    private record PageOutcome(boolean success, boolean dlq, ClinicalExtractionResult result) {}
}
