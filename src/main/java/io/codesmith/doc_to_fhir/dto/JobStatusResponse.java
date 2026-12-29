package io.codesmith.doc_to_fhir.dto;

import io.codesmith.doc_to_fhir.domain.JobStatus;
import io.codesmith.doc_to_fhir.domain.TriageOutcome;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record JobStatusResponse(
        UUID jobId,
        String tenantId,
        String filename,
        JobStatus status,
        int completedPages,
        int totalPages,
        TriageOutcome triageOutcome,
        Double confidence,
        List<String> warnings,
        List<String> validationIssues,
        String errorMessage,
        String dlqReason,
        int retryCount,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {}
