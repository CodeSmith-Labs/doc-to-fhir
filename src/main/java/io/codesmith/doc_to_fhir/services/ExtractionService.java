package io.codesmith.doc_to_fhir.services;

import ca.uhn.fhir.context.FhirContext;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import io.codesmith.doc_to_fhir.dto.ExtractionProvenance;
import io.codesmith.doc_to_fhir.dto.ValidationFailureResponse;
import io.codesmith.doc_to_fhir.dto.ValidationReport;
import io.codesmith.doc_to_fhir.utils.ClinicalMergeService;
import io.codesmith.doc_to_fhir.utils.ExtractionJsonParser;
import io.codesmith.doc_to_fhir.utils.PdfImageRenderer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hl7.fhir.r4.model.Bundle;
import org.springframework.beans.factory.annotation.Value;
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

/**
 * Author: subramanyamadimulam
 * Date: 23/12/26
 */

@Service
@RequiredArgsConstructor
@Slf4j
public class ExtractionService {

    private final OllamaVisionGateway ollamaVisionGateway;
    private final ExtractionJsonParser extractionJsonParser;
    private final ClinicalMapperService clinicalMapperService;
    private final FhirValidationService fhirValidationService;
    private final FhirContext fhirContext;

    @Value("${spring.ai.ollama.chat.model:unknown}")
    private String modelName;


    public ResponseEntity<?> extractDocument(Resource resource) throws Exception {
        byte[] pdfBytes = resource.getContentAsByteArray();
        String fileName = resource.getFilename();
        int totalPages = PdfImageRenderer.getPageCount(pdfBytes);
        List<ClinicalExtractionResult> pageResults = new ArrayList<>(totalPages);

        if (totalPages <= 0) {
            return ResponseEntity.badRequest().body("Document has no pages.");
        }

        // String documentId = auditRepository.createDocumentRecord(fileName, totalPages);

        // 1. Process Page 1 first to establish headerContext for pages 2..N
        ClinicalExtractionResult page1 = extractSinglePage(pdfBytes, 1, totalPages, fileName, "");
        String headerContext = buildHeaderContext(page1);
        pageResults.add(page1);

        // 2. Process Pages 2..N concurrently with Virtual Threads (no --enable-preview needed)
        if (totalPages > 1) {
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<ClinicalExtractionResult>> futures = IntStream.rangeClosed(2, totalPages)
                        .mapToObj(page -> executor.submit(() ->
                                extractSinglePage(pdfBytes, page, totalPages, fileName, headerContext)))
                        .toList();

                try {
                    // Await in exact page order (2..N) so merge stays deterministic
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

        // 3. Merge all pages into a single ClinicalExtractionResult
        ClinicalExtractionResult merged = ClinicalMergeService.merge(pageResults);
        // auditRepository.saveMergedResult(documentId, merged);

        // 4. Map to HL7 FHIR R4 Bundle (with Provenance) & validate
        String sha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(pdfBytes));
        ExtractionProvenance provenance = new ExtractionProvenance(sha256, fileName, modelName, Instant.now());
        Bundle bundle = clinicalMapperService.toFhirBundle(merged, provenance);
        ValidationReport report = fhirValidationService.validate(bundle);

        // 5. Persist audit/validation report
        // auditRepository.saveValidationReport(documentId, report.valid(), report.issues());

        if (report.valid()) {
            String fhirJson = fhirContext.newJsonParser()
                    .setPrettyPrint(true)
                    .encodeResourceToString(bundle);

            // auditRepository.saveFhirBundle(documentId, fhirJson);
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_JSON) // or MediaType.parseMediaType("application/fhir+json")
                    .header("X-Extraction-Confidence", String.valueOf(merged.confidence()))
                    .body(fhirJson);
        }

        log.warn("FHIR validation failed for {} with {} issue(s): {}", fileName, report.issues().size(), report.issues());
        return ResponseEntity.status(422)
                .contentType(MediaType.APPLICATION_JSON)
                .body(new ValidationFailureResponse(
                        false,
                        report.issues(),
                        merged.confidence(),
                        merged.warnings()
                ));
    }

    private ClinicalExtractionResult extractSinglePage(byte[] pdfBytes, int pageNumber, int totalPages, String fileName, String headerContext) throws Exception {

        // CPU-bound PDFBox rendering runs outside the Resilience4j bulkhead
        Resource pageResource = PdfImageRenderer.renderPageAsResource(pdfBytes, pageNumber);

        // Resilience4j @Retry -> @CircuitBreaker -> @Bulkhead guards the Ollama call
        String rawJson = ollamaVisionGateway.extractPage(
                pageNumber,
                totalPages,
                fileName,
                headerContext,
                MimeTypeUtils.IMAGE_JPEG,
                pageResource
        );

        ClinicalExtractionResult parsed = extractionJsonParser.parse(rawJson, pageNumber);

        // Persist each page immediately (allows resuming if a later page fails)
        // auditRepository.savePageResult(documentId, pageNumber, rawJson, parsed);

        return parsed;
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
