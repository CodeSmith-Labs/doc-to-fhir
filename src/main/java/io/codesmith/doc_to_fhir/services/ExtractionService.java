package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import io.codesmith.doc_to_fhir.dto.ValidationReport;
import io.codesmith.doc_to_fhir.utils.ClinicalMergeService;
import io.codesmith.doc_to_fhir.utils.ExtractionJsonParser;
import io.codesmith.doc_to_fhir.utils.PdfImageRenderer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.hl7.fhir.r4.formats.IParser;
import org.hl7.fhir.r4.formats.JsonParser;
import org.hl7.fhir.r4.model.Bundle;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.reader.tika.TikaDocumentReader;
import org.springframework.core.io.Resource;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeTypeUtils;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.stream.IntStream;

/**
 * Author: subramanyamadimulam
 * Date: 23/12/26
 */

@Service
@RequiredArgsConstructor
@Slf4j
public class ExtractionService {

    private final ChatClient fhirExtractorChatClient;
    private final ExtractionJsonParser extractionJsonParser;
    private final ClinicalMapperService clinicalMapperService;
    private final FhirValidationService fhirValidationService;

    // Tune permits to match OLLAMA_NUM_PARALLEL (2 is generally safe on M2 32GB)
    private static final int MAX_CONCURRENT_LLM_CALLS = 2;
    private final Semaphore llmConcurrencyLimit = new Semaphore(MAX_CONCURRENT_LLM_CALLS);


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

                // Await in exact page order (2..N) so merge stays deterministic
                for (var future : futures) {
                    pageResults.add(future.get());
                }
            }
        }

        // 3. Merge all pages into a single ClinicalExtractionResult
        ClinicalExtractionResult merged = ClinicalMergeService.merge(pageResults);
        // auditRepository.saveMergedResult(documentId, merged);

        // 4. Map to HL7 FHIR R4 Bundle & validate
        Bundle bundle = clinicalMapperService.toFhirBundle(merged);
        ValidationReport report = fhirValidationService.validate(bundle);

        // 5. Persist audit/validation report
        // auditRepository.saveValidationReport(documentId, report.valid(), report.issues());

        if (report.valid()) {
            String fhirJson = new JsonParser()
                    .setOutputStyle(IParser.OutputStyle.PRETTY)
                    .composeString(bundle);

            // auditRepository.saveFhirBundle(documentId, fhirJson);
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_JSON) // or MediaType.parseMediaType("application/fhir+json")
                    .body(fhirJson);
        }

        return ResponseEntity.ok(report.issues());
    }

    private ClinicalExtractionResult extractSinglePage(byte[] pdfBytes, int pageNumber, int totalPages, String fileName, String headerContext) throws Exception {

        // CPU-bound PDFBox rendering runs outside the Ollama semaphore
        Resource pageResource = PdfImageRenderer.renderPageAsResource(pdfBytes, pageNumber);

        // Acquire permit only around the Ollama inference call
        llmConcurrencyLimit.acquire();
        String rawJson;
        try {
            rawJson = fhirExtractorChatClient.prompt()
                    .user(u -> u
                            .param("pageNumber", pageNumber)
                            .param("totalPages", totalPages)
                            .param("fileName", fileName)
                            .param("headerContext", headerContext)
                            .media(MimeTypeUtils.IMAGE_JPEG, pageResource))
                    .call()
                    .content();
        } finally {
            llmConcurrencyLimit.release();
        }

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
