package io.codesmith.doc_to_fhir.dto;

import java.time.Instant;
import java.util.List;

public record ExtractionProvenance(
        String documentSha256,
        String filename,
        String modelName,
        Instant extractedAt,
        List<Integer> pageNumbers,
        String promptVersion,
        String tenantId
) {
    public ExtractionProvenance {
        pageNumbers = pageNumbers == null ? List.of() : List.copyOf(pageNumbers);
        promptVersion = (promptVersion == null || promptVersion.isBlank()) ? "v1.0" : promptVersion.trim();
        tenantId = (tenantId == null || tenantId.isBlank()) ? "default" : tenantId.trim();
    }

    public ExtractionProvenance(String documentSha256, String filename, String modelName, Instant extractedAt) {
        this(documentSha256, filename, modelName, extractedAt, List.of(), "v1.0", "default");
    }
}
