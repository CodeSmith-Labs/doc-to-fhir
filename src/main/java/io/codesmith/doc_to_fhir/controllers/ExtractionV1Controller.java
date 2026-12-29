package io.codesmith.doc_to_fhir.controllers;

import io.codesmith.doc_to_fhir.dto.AuditEventResponse;
import io.codesmith.doc_to_fhir.dto.ExtractionPageResponse;
import io.codesmith.doc_to_fhir.dto.JobAcceptedResponse;
import io.codesmith.doc_to_fhir.dto.JobStatusResponse;
import io.codesmith.doc_to_fhir.services.ExtractionJobService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/extractions")
@RequiredArgsConstructor
public class ExtractionV1Controller {

    private static final byte[] PDF_MAGIC = {'%', 'P', 'D', 'F', '-'};
    private static final String DEFAULT_TENANT = "default";
    private static final MediaType FHIR_JSON = MediaType.parseMediaType("application/fhir+json");

    private final ExtractionJobService extractionJobService;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<JobAcceptedResponse> submitExtraction(
            @RequestHeader(value = "X-Tenant-Id", required = false) String tenantHeader,
            @RequestParam("file") MultipartFile file) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded file must not be empty.");
        }
        if (!isPdf(file)) {
            throw new IllegalArgumentException("Only PDF documents are supported.");
        }
        String tenantId = normalizeTenant(tenantHeader);
        JobAcceptedResponse response = extractionJobService.submitJob(tenantId, file);
        HttpStatus status = response.duplicate() ? HttpStatus.OK : HttpStatus.ACCEPTED;
        return ResponseEntity.status(status).body(response);
    }

    @GetMapping
    public ResponseEntity<List<JobStatusResponse>> listJobs(
            @RequestHeader(value = "X-Tenant-Id", required = false) String tenantHeader) {
        return ResponseEntity.ok(extractionJobService.listJobs(normalizeTenant(tenantHeader)));
    }

    @GetMapping("/{jobId}")
    public ResponseEntity<JobStatusResponse> getStatus(
            @RequestHeader(value = "X-Tenant-Id", required = false) String tenantHeader,
            @PathVariable UUID jobId) {
        return ResponseEntity.ok(extractionJobService.getStatus(normalizeTenant(tenantHeader), jobId));
    }

    @GetMapping("/{jobId}/pages")
    public ResponseEntity<List<ExtractionPageResponse>> getPages(
            @RequestHeader(value = "X-Tenant-Id", required = false) String tenantHeader,
            @PathVariable UUID jobId) {
        return ResponseEntity.ok(extractionJobService.getPages(normalizeTenant(tenantHeader), jobId));
    }

    @GetMapping("/{jobId}/events")
    public ResponseEntity<List<AuditEventResponse>> getEvents(
            @RequestHeader(value = "X-Tenant-Id", required = false) String tenantHeader,
            @PathVariable UUID jobId) {
        return ResponseEntity.ok(extractionJobService.getEvents(normalizeTenant(tenantHeader), jobId));
    }

    @GetMapping("/{jobId}/bundle")
    public ResponseEntity<String> getBundle(
            @RequestHeader(value = "X-Tenant-Id", required = false) String tenantHeader,
            @PathVariable UUID jobId) {
        String bundleJson = extractionJobService.getValidatedBundle(normalizeTenant(tenantHeader), jobId);
        return ResponseEntity.ok()
                .contentType(FHIR_JSON)
                .body(bundleJson);
    }

    @PostMapping("/{jobId}/retry")
    public ResponseEntity<JobAcceptedResponse> retryJob(
            @RequestHeader(value = "X-Tenant-Id", required = false) String tenantHeader,
            @PathVariable UUID jobId) {
        JobAcceptedResponse response = extractionJobService.retryJob(normalizeTenant(tenantHeader), jobId);
        return ResponseEntity.accepted().body(response);
    }

    private String normalizeTenant(String tenantHeader) {
        if (tenantHeader == null || tenantHeader.isBlank()) {
            return DEFAULT_TENANT;
        }
        String trimmed = tenantHeader.trim();
        if (trimmed.length() > 64 || !trimmed.matches("[A-Za-z0-9._-]+")) {
            throw new IllegalArgumentException("Invalid X-Tenant-Id header.");
        }
        return trimmed;
    }

    private boolean isPdf(MultipartFile file) throws IOException {
        try (InputStream in = file.getInputStream()) {
            byte[] header = in.readNBytes(PDF_MAGIC.length);
            return Arrays.equals(header, PDF_MAGIC);
        }
    }
}
