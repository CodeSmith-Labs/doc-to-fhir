package io.codesmith.doc_to_fhir.domain;

public enum AuditEventType {
    JOB_SUBMITTED,
    JOB_DUPLICATE_HIT,
    JOB_STARTED,
    PAGE_COMPLETED,
    PAGE_FAILED,
    PAGE_DLQ,
    JOB_COMPLETED,
    JOB_NEEDS_REVIEW,
    JOB_FAILED,
    JOB_DLQ,
    JOB_RETRY_REQUESTED
}
