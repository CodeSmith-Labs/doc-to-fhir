package io.codesmith.doc_to_fhir.controllers;

import io.codesmith.doc_to_fhir.config.TenantContextResolver;
import io.codesmith.doc_to_fhir.dto.AuditEventResponse;
import io.codesmith.doc_to_fhir.dto.ExtractionPageResponse;
import io.codesmith.doc_to_fhir.dto.JobAcceptedResponse;
import io.codesmith.doc_to_fhir.dto.JobStatusResponse;
import io.codesmith.doc_to_fhir.dto.ReviewDecisionRequest;
import io.codesmith.doc_to_fhir.services.ExtractionEventStreamService;
import io.codesmith.doc_to_fhir.services.ExtractionJobService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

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
    private static final MediaType FHIR_JSON = MediaType.parseMediaType("application/fhir+json");

    private final ExtractionJobService extractionJobService;
    private final ExtractionEventStreamService eventStreamService;
    private final TenantContextResolver tenantContextResolver;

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

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter streamEvents(
            @RequestHeader(value = "X-Tenant-Id", required = false) String tenantHeader) {
        return eventStreamService.subscribe(normalizeTenant(tenantHeader));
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

    @PostMapping("/{jobId}/review")
    public ResponseEntity<JobStatusResponse> reviewJob(
            @RequestHeader(value = "X-Tenant-Id", required = false) String tenantHeader,
            @PathVariable UUID jobId,
            @Valid @RequestBody ReviewDecisionRequest request) {
        String tenantId = normalizeTenant(tenantHeader);
        String reviewer = tenantContextResolver.resolveReviewer(request.reviewer());
        return ResponseEntity.ok(extractionJobService.reviewJob(tenantId, jobId, request, reviewer));
    }

    @GetMapping("/{jobId}/pages/{pageNumber}/image")
    public ResponseEntity<byte[]> getPageImage(
            @RequestHeader(value = "X-Tenant-Id", required = false) String tenantHeader,
            @PathVariable UUID jobId,
            @PathVariable int pageNumber) throws IOException {
        byte[] png = extractionJobService.getPageImageBytes(normalizeTenant(tenantHeader), jobId, pageNumber);
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .cacheControl(CacheControl.noStore().cachePrivate())
                .body(png);
    }

    private String normalizeTenant(String tenantHeader) {
        return tenantContextResolver.resolveTenant(tenantHeader);
    }

    private boolean isPdf(MultipartFile file) throws IOException {
        try (InputStream in = file.getInputStream()) {
            byte[] header = in.readNBytes(PDF_MAGIC.length);
            return Arrays.equals(header, PDF_MAGIC);
        }
    }
}
