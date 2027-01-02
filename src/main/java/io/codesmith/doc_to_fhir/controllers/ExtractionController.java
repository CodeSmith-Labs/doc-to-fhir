package io.codesmith.doc_to_fhir.controllers;

import io.codesmith.doc_to_fhir.config.TenantContextResolver;
import io.codesmith.doc_to_fhir.services.ExtractionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;

/**
 * Author: subramanyamadimulam
 * Date: 23/12/26
 */

@RestController
@RequestMapping("/api/extractors")
@RequiredArgsConstructor
public class ExtractionController {

    private static final byte[] PDF_MAGIC = {'%', 'P', 'D', 'F', '-'};

    private final ExtractionService extractionService;
    private final TenantContextResolver tenantContextResolver;

    @PostMapping(value = "/r4", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    ResponseEntity<?> extractR4(
            @RequestHeader(value = "X-Tenant-Id", required = false) String tenantHeader,
            @RequestParam("file") MultipartFile file) throws Exception {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded file must not be empty.");
        }
        if (!isPdf(file)) {
            throw new IllegalArgumentException("Only PDF documents are supported.");
        }
        String tenantId = tenantContextResolver.resolveTenant(tenantHeader);
        return extractionService.extractDocument(file.getResource(), tenantId);
    }

    private boolean isPdf(MultipartFile file) throws IOException {
        try (InputStream in = file.getInputStream()) {
            byte[] header = in.readNBytes(PDF_MAGIC.length);
            return Arrays.equals(header, PDF_MAGIC);
        }
    }
}
