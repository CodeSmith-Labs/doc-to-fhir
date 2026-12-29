package io.codesmith.doc_to_fhir.dto;

import io.codesmith.doc_to_fhir.domain.PageStatus;

import java.time.OffsetDateTime;

public record ExtractionPageResponse(
        int pageNumber,
        PageStatus status,
        Double confidence,
        int retryCount,
        Long latencyMs,
        boolean dlqFlag,
        String errorMessage,
        boolean hasRenderedImage,
        OffsetDateTime updatedAt
) {}
