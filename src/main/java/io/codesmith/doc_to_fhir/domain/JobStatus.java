package io.codesmith.doc_to_fhir.domain;

public enum JobStatus {
    PENDING,
    PROCESSING,
    NEEDS_REVIEW,
    COMPLETED,
    REJECTED,
    FAILED
}
