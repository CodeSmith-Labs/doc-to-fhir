package io.codesmith.doc_to_fhir.services;

import ca.uhn.fhir.context.FhirContext;
import io.codesmith.doc_to_fhir.config.ExtractionProperties;
import io.codesmith.doc_to_fhir.domain.*;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import io.codesmith.doc_to_fhir.dto.ClinicalSanityReport;
import io.codesmith.doc_to_fhir.dto.ExtractionPageRequest;
import io.codesmith.doc_to_fhir.dto.ExtractionProvenance;
import io.codesmith.doc_to_fhir.dto.ValidationReport;
import io.codesmith.doc_to_fhir.exceptions.PoisonPillDocumentException;
import io.codesmith.doc_to_fhir.observability.ExtractionMetrics;
import io.codesmith.doc_to_fhir.repositories.ExtractionJobRepository;
import io.codesmith.doc_to_fhir.repositories.ExtractionPageRepository;
import io.codesmith.doc_to_fhir.services.llm.DocumentExtractionClient;
import io.codesmith.doc_to_fhir.services.storage.BlobStorageService;
import io.codesmith.doc_to_fhir.utils.ClinicalMergeService;
import io.codesmith.doc_to_fhir.utils.ExtractionJsonParser;
import io.codesmith.doc_to_fhir.utils.PdfImageRenderer;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.hl7.fhir.r4.model.Bundle;
import org.slf4j.MDC;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.MimeTypeUtils;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;

@Service
@RequiredArgsConstructor
@Slf4j
public class AsyncExtractionWorker {

    private final ExtractionJobRepository jobRepository;
    private final ExtractionPageRepository pageRepository;
    private final BlobStorageService blobStorageService;
    private final DocumentExtractionClient extractionClient;
    private final ExtractionJsonParser extractionJsonParser;
    private final ClinicalSanityValidator clinicalSanityValidator;
    private final ClinicalMapperService clinicalMapperService;
    private final FhirValidationService fhirValidationService;
    private final TriageService triageService;
    private final FhirContext fhirContext;
    private final AuditService auditService;
    private final DeadLetterPublisher deadLetterPublisher;
    private final ExtractionProperties extractionProperties;
    private final ExtractionMetrics extractionMetrics;
    private final OutboundDeliveryService outboundDeliveryService;
    private final TransactionTemplate transactionTemplate;
    private final JsonMapper jsonMapper;
    private final ExecutorService extractionTaskExecutor;

    private final String workerId = buildWorkerId();

    private static String buildWorkerId() {
        String host = System.getenv().getOrDefault("HOSTNAME", "local");
        return (host + "-" + UUID.randomUUID().toString().substring(0, 8));
    }

    public void processJob(UUID jobId) {
        JobSnapshot job = claimPendingJob(jobId);
        if (job == null) {
            return;
        }

        long jobStartNanos = System.nanoTime();
        String prevTenant = MDC.get("tenantId");
        String prevJob = MDC.get("jobId");
        MDC.put("tenantId", job.tenantId());
        MDC.put("jobId", job.id().toString());
        extractionMetrics.jobStarted();
        auditService.record(job.id(), job.tenantId(), AuditEventType.JOB_STARTED, null,
                Map.of("provider", extractionClient.providerName(), "model", extractionClient.modelName()));

        log.info("Extraction job started jobId={} tenantId={} traceId={} model={}",
                job.id(), job.tenantId(), MDC.get("traceId"), extractionClient.modelName());

        Path tempPdf = null;
        Thread heartbeatThread = startHeartbeat(job.id());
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
                finalizeJob(job, new ArrayList<>(completedResults.values()),
                        new ArrayList<>(completedResults.keySet()), jobStartNanos);
                return;
            }

            ExtractionPage page1Pending = pendingPages.stream()
                    .filter(p -> p.getPageNumber() == 1)
                    .findFirst()
                    .orElse(null);

            final Path pdfForRendering = tempPdf;
            boolean anyFailed = false;
            boolean anyPageDlq = false;

            try (PDDocument openPdf = Loader.loadPDF(pdfForRendering.toFile())) {
                Object pdfLock = new Object();
                if (page1Pending != null) {
                    PageOutcome outcome = processSinglePage(job, page1Pending, totalPages, "", openPdf, pdfLock);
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
                    int pageConcurrency = Math.max(1, extractionProperties.getMaxConcurrentPagesPerJob());
                    Semaphore pagePermits = new Semaphore(pageConcurrency);
                    List<Future<PageOutcome>> futures = pendingPages.stream()
                            .map(page -> extractionTaskExecutor.submit(() -> {
                                pagePermits.acquire();
                                try {
                                    return processSinglePage(job, page, totalPages, headerContext, openPdf, pdfLock);
                                } finally {
                                    pagePermits.release();
                                }
                            }))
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
                            markJobFailed(job, "Async worker interrupted", false, jobStartNanos);
                            return;
                        } catch (Exception ex) {
                            log.error("Page execution error jobId={} tenantId={} pageNumber={} traceId={} type={}",
                                    job.id(), job.tenantId(), page.getPageNumber(), MDC.get("traceId"),
                                    ex.getClass().getSimpleName());
                            anyFailed = true;
                            boolean dlq = recordPageFailure(job, page.getId(), page.getPageNumber(),
                                    ex.getClass().getSimpleName(), false, true);
                            if (dlq) {
                                anyPageDlq = true;
                            }
                        }
                    }
                }
            }

            if (anyFailed || completedResults.size() < totalPages) {
                String message = "Extraction incomplete: %d of %d pages completed."
                        .formatted(completedResults.size(), totalPages);
                markJobFailed(job, message, anyPageDlq, jobStartNanos);
                return;
            }

            finalizeJob(job, new ArrayList<>(completedResults.values()),
                    new ArrayList<>(completedResults.keySet()), jobStartNanos);

        } catch (PoisonPillDocumentException ex) {
            markJobFailed(job, ex.getMessage(), true, jobStartNanos);
        } catch (Exception ex) {
            log.error("Extraction job failed jobId={} tenantId={} traceId={} type={}",
                    job.id(), job.tenantId(), MDC.get("traceId"), ex.getClass().getSimpleName());
            markJobFailed(job, ex.getClass().getSimpleName(), false, jobStartNanos);
        } finally {
            heartbeatThread.interrupt();
            extractionMetrics.jobFinished();
            if (prevTenant == null) MDC.remove("tenantId"); else MDC.put("tenantId", prevTenant);
            if (prevJob == null) MDC.remove("jobId"); else MDC.put("jobId", prevJob);
            if (tempPdf != null) {
                try {
                    Files.deleteIfExists(tempPdf);
                } catch (IOException ex) {
                    log.warn("Temp PDF cleanup failed jobId={} tenantId={} traceId={}",
                            job.id(), job.tenantId(), MDC.get("traceId"));
                }
            }
        }
    }

    private Thread startHeartbeat(UUID jobId) {
        long intervalMs = Math.max(5000L, extractionProperties.getHeartbeatIntervalSeconds() * 1000L);
        return Thread.ofVirtual().name("doc-heartbeat-" + jobId.toString().substring(0, 8)).start(() -> {
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    Thread.sleep(intervalMs);
                    transactionTemplate.executeWithoutResult(
                            status -> jobRepository.renewHeartbeat(jobId, workerId, OffsetDateTime.now()));
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                } catch (Exception ex) {
                    log.debug("Heartbeat renewal skipped jobId={} type={}", jobId, ex.getClass().getSimpleName());
                }
            }
        });
    }

    private JobSnapshot claimPendingJob(UUID jobId) {
        return transactionTemplate.execute(status -> {
            int updated = jobRepository.claimJobWithLease(jobId, workerId, OffsetDateTime.now());
            if (updated == 0) {
                log.info("Skipping non-PENDING or already-leased jobId={} traceId={}", jobId, MDC.get("traceId"));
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
            return PdfImageRenderer.preflight(tempPdf, extractionProperties.getMaxPagesPerDocument());
        } catch (Exception ex) {
            throw new PoisonPillDocumentException("PDF pre-flight failed: " + ex.getMessage(), ex);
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
                                          PDDocument openPdf,
                                          Object pdfLock) {
        long startNanos = System.nanoTime();
        String model = extractionClient.modelName();
        String provider = extractionClient.providerName();
        try {
            String imageKey = page.getImageObjectKey();
            byte[] pngBytes;
            if (imageKey != null && !imageKey.isBlank()) {
                pngBytes = blobStorageService.getObjectBytes(imageKey);
            } else {
                synchronized (pdfLock) {
                    pngBytes = PdfImageRenderer.renderPageAsPngBytes(openPdf, page.getPageNumber());
                }
                imageKey = blobStorageService.putPagePng(job.tenantId(), job.id(), page.getPageNumber(), pngBytes);
                savePageImageKey(page.getId(), imageKey);
            }

            Resource pageResource = new ByteArrayResource(pngBytes) {
                @Override
                public String getFilename() {
                    return "page-" + page.getPageNumber() + ".png";
                }
            };

            long llmLatencyMs = 0L;
            String rawJson = null;
            int maxWaits = Math.max(0, extractionProperties.getMaxResilienceWaits());
            long backoffMs = Math.max(0L, extractionProperties.getResilienceBackoffMs());
            for (int waitAttempt = 0; ; waitAttempt++) {
                try {
                    long llmStart = System.nanoTime();
                    rawJson = extractionClient.extractPage(new ExtractionPageRequest(
                            page.getPageNumber(),
                            totalPages,
                            job.filename(),
                            headerContext,
                            MimeTypeUtils.IMAGE_PNG,
                            pageResource
                    ));
                    llmLatencyMs = (System.nanoTime() - llmStart) / 1_000_000L;
                    break;
                } catch (BulkheadFullException | CallNotPermittedException ex) {
                    if (waitAttempt >= maxWaits) {
                        throw ex;
                    }
                    log.info("Waiting for VLM capacity/circuit breaker jobId={} tenantId={} pageNumber={} waitAttempt={}/{} backoffMs={} type={}",
                            job.id(), job.tenantId(), page.getPageNumber(),
                            waitAttempt + 1, maxWaits, backoffMs, ex.getClass().getSimpleName());
                    if (backoffMs > 0) {
                        try {
                            Thread.sleep(backoffMs);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            throw ex;
                        }
                    }
                }
            }
            extractionMetrics.recordLlmLatency(model, provider, llmLatencyMs);

            ClinicalExtractionResult parsed = extractionJsonParser.parse(rawJson, page.getPageNumber());
            long latencyMs = (System.nanoTime() - startNanos) / 1_000_000L;
            String parsedJson = jsonMapper.writeValueAsString(parsed);

            recordPageCompleted(job, page.getId(), page.getPageNumber(), imageKey, rawJson, parsedJson,
                    parsed.confidence(), latencyMs);
            extractionMetrics.recordPageOutcome("completed", model, latencyMs);
            log.info("Page extracted jobId={} tenantId={} pageNumber={} traceId={} latencyMs={}",
                    job.id(), job.tenantId(), page.getPageNumber(), MDC.get("traceId"), latencyMs);
            return new PageOutcome(true, false, parsed);

        } catch (PoisonPillDocumentException ex) {
            long latencyMs = (System.nanoTime() - startNanos) / 1_000_000L;
            boolean dlq = recordPageFailure(job, page.getId(), page.getPageNumber(), ex.getMessage(), true, true);
            extractionMetrics.recordPageOutcome(dlq ? "dlq" : "failed", model, latencyMs);
            return new PageOutcome(false, dlq, null);
        } catch (BulkheadFullException | CallNotPermittedException ex) {
            long latencyMs = (System.nanoTime() - startNanos) / 1_000_000L;
            log.warn("Page deferred by resilience guard jobId={} tenantId={} pageNumber={} traceId={} type={}",
                    job.id(), job.tenantId(), page.getPageNumber(), MDC.get("traceId"), ex.getClass().getSimpleName());
            recordPageFailure(job, page.getId(), page.getPageNumber(), ex.getClass().getSimpleName(), false, false);
            extractionMetrics.recordPageOutcome("deferred", model, latencyMs);
            return new PageOutcome(false, false, null);
        } catch (Exception ex) {
            long latencyMs = (System.nanoTime() - startNanos) / 1_000_000L;
            log.warn("Page extraction failed jobId={} tenantId={} pageNumber={} traceId={} type={}",
                    job.id(), job.tenantId(), page.getPageNumber(), MDC.get("traceId"), ex.getClass().getSimpleName());
            boolean dlq = recordPageFailure(job, page.getId(), page.getPageNumber(),
                    ex.getClass().getSimpleName(), false, true);
            extractionMetrics.recordPageOutcome(dlq ? "dlq" : "failed", model, latencyMs);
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

    private void finalizeJob(JobSnapshot job,
                             List<ClinicalExtractionResult> pageResults,
                             List<Integer> pageNumbers,
                             long jobStartNanos) throws Exception {
        ClinicalExtractionResult merged = ClinicalMergeService.merge(pageResults);
        ClinicalSanityReport sanityReport = clinicalSanityValidator.validate(merged);

        ExtractionProvenance provenance = new ExtractionProvenance(
                job.documentSha256(),
                job.filename(),
                extractionClient.modelName(),
                Instant.now(),
                pageNumbers,
                extractionProperties.getPromptVersion(),
                job.tenantId()
        );
        Bundle bundle = clinicalMapperService.toFhirBundle(merged, provenance);
        ValidationReport fhirReport = fhirValidationService.validate(bundle);

        TriageService.TriageDecision decision = triageService.evaluate(merged, fhirReport, sanityReport);

        List<String> combinedIssues = new ArrayList<>(fhirReport.issues());
        combinedIssues.addAll(sanityReport.messages());
        ValidationReport combinedReport = new ValidationReport(
                fhirReport.valid() && !sanityReport.hasRejects(), combinedIssues);

        extractionMetrics.recordConfidence(merged.confidence());
        extractionMetrics.recordFhirValidation(combinedReport.valid(), fhirReport.issues());

        String bundleJson = decision.outcome() == TriageOutcome.REJECTED
                ? null
                : fhirContext.newJsonParser().setPrettyPrint(true).encodeResourceToString(bundle);
        String reportJson = jsonMapper.writeValueAsString(combinedReport);
        String warningsJson = jsonMapper.writeValueAsString(merged.warnings());

        ExtractionJob finalized = transactionTemplate.execute(status -> {
            ExtractionJob entity = jobRepository.findById(job.id()).orElseThrow();
            entity.setStatus(decision.status());
            entity.setTriageOutcome(decision.outcome());
            entity.setConfidence(merged.confidence());
            entity.setWarningsJson(warningsJson);
            entity.setValidationReportJson(reportJson);
            entity.setFhirBundleJson(bundleJson);
            entity.setCompletedPages(pageResults.size());
            entity.setErrorMessage(decision.outcome() == TriageOutcome.REJECTED
                    ? "Bundle rejected by FHIR validation or clinical safety rules." : null);
            entity.setDlqReason(null);
            entity.setLockedBy(null);
            entity.setHeartbeatAt(null);
            return jobRepository.save(entity);
        });

        AuditEventType eventType = switch (decision.outcome()) {
            case AUTO_APPROVED, HUMAN_APPROVED -> AuditEventType.JOB_COMPLETED;
            case NEEDS_REVIEW -> AuditEventType.JOB_NEEDS_REVIEW;
            case REJECTED, FAILED_DLQ -> AuditEventType.JOB_FAILED;
        };
        auditService.record(job.id(), job.tenantId(), eventType, null,
                Map.of(
                        "valid", combinedReport.valid(),
                        "triage", decision.outcome().name(),
                        "confidence", merged.confidence(),
                        "issuesCount", combinedIssues.size()
                ));
        extractionMetrics.recordJobCompleted(job.tenantId(), decision.status(), decision.outcome(),
                Duration.ofNanos(System.nanoTime() - jobStartNanos));
        log.info("Extraction job finalized jobId={} tenantId={} traceId={} status={} triage={} pages={} issuesCount={}",
                job.id(), job.tenantId(), MDC.get("traceId"),
                decision.status(), decision.outcome(), pageResults.size(), combinedIssues.size());

        if (finalized != null && decision.outcome() == TriageOutcome.AUTO_APPROVED) {
            outboundDeliveryService.deliverIfApproved(finalized);
        }
    }

    private void markJobFailed(JobSnapshot job, String reason, boolean dlq, long jobStartNanos) {
        TriageOutcome triage = dlq ? TriageOutcome.FAILED_DLQ : null;
        transactionTemplate.executeWithoutResult(status -> jobRepository.findById(job.id()).ifPresent(entity -> {
            entity.setStatus(JobStatus.FAILED);
            entity.setErrorMessage(reason);
            entity.setLockedBy(null);
            entity.setHeartbeatAt(null);
            if (dlq) {
                entity.setTriageOutcome(TriageOutcome.FAILED_DLQ);
                entity.setDlqReason(reason);
            }
            jobRepository.save(entity);
        }));

        auditService.record(job.id(), job.tenantId(), AuditEventType.JOB_FAILED, null,
                Map.of("error", reason == null ? "unknown" : reason, "dlq", dlq));
        extractionMetrics.recordJobCompleted(job.tenantId(), JobStatus.FAILED, triage,
                Duration.ofNanos(System.nanoTime() - jobStartNanos));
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
