package io.codesmith.doc_to_fhir.dto;

import java.time.Instant;

public record ExtractionProvenance(
        String documentSha256,
        String filename,
        String modelName,
        Instant extractedAt
) {}
