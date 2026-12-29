package io.codesmith.doc_to_fhir.dto;

import io.codesmith.doc_to_fhir.domain.JobStatus;

import java.util.UUID;

public record JobAcceptedResponse(
        UUID jobId,
        JobStatus status,
        boolean duplicate
) {}
