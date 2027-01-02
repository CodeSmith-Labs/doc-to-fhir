package io.codesmith.doc_to_fhir.services;

import ca.uhn.fhir.context.FhirContext;
import io.codesmith.doc_to_fhir.config.ExtractionProperties;
import io.codesmith.doc_to_fhir.domain.TriageOutcome;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import io.codesmith.doc_to_fhir.dto.ClinicalSanityReport;
import io.codesmith.doc_to_fhir.dto.ExtractionPageRequest;
import io.codesmith.doc_to_fhir.dto.ExtractionProvenance;
import io.codesmith.doc_to_fhir.dto.ValidationFailureResponse;
import io.codesmith.doc_to_fhir.dto.ValidationReport;
import io.codesmith.doc_to_fhir.observability.ExtractionMetrics;
import io.codesmith.doc_to_fhir.services.llm.DocumentExtractionClient;
import io.codesmith.doc_to_fhir.utils.ClinicalMergeService;
import io.codesmith.doc_to_fhir.utils.ExtractionJsonParser;
import io.codesmith.doc_to_fhir.utils.PdfImageRenderer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hl7.fhir.r4.model.Bundle;
import org.slf4j.MDC;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeTypeUtils;

import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

@Service
@RequiredArgsConstructor
@Slf4j
public class ExtractionService {

    private final DocumentExtractionClient extractionClient;
    private final ExtractionJsonParser extractionJsonParser;
    private final ClinicalSanityValidator clinicalSanityValidator;
    private final ClinicalMapperService clinicalMapperService;
    private final FhirValidationService fhirValidationService;
    private final TriageService triageService;
    private final ExtractionProperties extractionProperties;
    private final ExtractionMetrics extractionMetrics;
    private final FhirContext fhirContext;

    public ResponseEntity<?> extractDocument(Resource resource) throws Exception {
        return extractDocument(resource, "default");
    }

    public ResponseEntity<?> extractDocument(Resource resource, String tenantId) throws Exception {
        byte[] pdfBytes = resource.getContentAsByteArray();
        String fileName = resource.getFilename();
        int totalPages = PdfImageRenderer.getPageCount(pdfBytes);
        List<ClinicalExtractionResult> pageResults = new ArrayList<>(totalPages);

        if (totalPages <= 0) {
            return ResponseEntity.badRequest().body("Document has no pages.");
        }

        ClinicalExtractionResult page1 = extractSinglePage(pdfBytes, 1, totalPages, fileName, "");
        String headerContext = buildHeaderContext(page1);
        pageResults.add(page1);

        if (totalPages > 1) {
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<ClinicalExtractionResult>> futures = IntStream.rangeClosed(2, totalPages)
                        .mapToObj(page -> executor.submit(() ->
                                extractSinglePage(pdfBytes, page, totalPages, fileName, headerContext)))
                        .toList();

                try {
                    for (var future : futures) {
                        pageResults.add(future.get());
                    }
                } catch (InterruptedException ex) {
                    futures.forEach(f -> f.cancel(true));
                    Thread.currentThread().interrupt();
                    throw ex;
                } catch (ExecutionException ex) {
                    futures.forEach(f -> f.cancel(true));
                    Throwable cause = ex.getCause();
                    if (cause instanceof Exception e) {
                        throw e;
                    }
                    throw ex;
                }
            }
        }

        ClinicalExtractionResult merged = ClinicalMergeService.merge(pageResults);
        ClinicalSanityReport sanityReport = clinicalSanityValidator.validate(merged);

        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pdfBytes));
        List<Integer> pageNumbers = IntStream.rangeClosed(1, totalPages).boxed().toList();
        ExtractionProvenance provenance = new ExtractionProvenance(
                sha256, fileName, extractionClient.modelName(), Instant.now(),
                pageNumbers, extractionProperties.getPromptVersion(), tenantId
        );
        Bundle bundle = clinicalMapperService.toFhirBundle(merged, provenance);
        ValidationReport report = fhirValidationService.validate(bundle);
        TriageService.TriageDecision decision = triageService.evaluate(merged, report, sanityReport);

        List<String> allIssues = new ArrayList<>(report.issues());
        allIssues.addAll(sanityReport.messages());
        extractionMetrics.recordFhirValidation(report.valid() && !sanityReport.hasRejects(), report.issues());

        if (decision.outcome() != TriageOutcome.REJECTED) {
            String fhirJson = fhirContext.newJsonParser()
                    .setPrettyPrint(true)
                    .encodeResourceToString(bundle);

            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-Extraction-Confidence", String.valueOf(merged.confidence()))
                    .header("X-Triage-Outcome", decision.outcome().name())
                    .body(fhirJson);
        }

        // PHI-safe logging: never emit filename, raw FHIR JSON, or patient content
        log.warn("Sync extraction rejected tenantId={} traceId={} pages={} issuesCount={}",
                tenantId, MDC.get("traceId"), totalPages, allIssues.size());
        return ResponseEntity.status(422)
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-Triage-Outcome", decision.outcome().name())
                .body(new ValidationFailureResponse(
                        false,
                        allIssues,
                        merged.confidence(),
                        merged.warnings()
                ));
    }

    private ClinicalExtractionResult extractSinglePage(byte[] pdfBytes, int pageNumber, int totalPages, String fileName, String headerContext) throws Exception {
        Resource pageResource = PdfImageRenderer.renderPageAsResource(pdfBytes, pageNumber);
        long llmStart = System.nanoTime();
        String rawJson = extractionClient.extractPage(new ExtractionPageRequest(
                pageNumber,
                totalPages,
                fileName,
                headerContext,
                MimeTypeUtils.IMAGE_JPEG,
                pageResource
        ));
        long llmLatencyMs = (System.nanoTime() - llmStart) / 1_000_000L;
        extractionMetrics.recordLlmLatency(extractionClient.modelName(), extractionClient.providerName(), llmLatencyMs);
        extractionMetrics.recordPageOutcome("completed", extractionClient.modelName(), llmLatencyMs);
        return extractionJsonParser.parse(rawJson, pageNumber);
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
}
