package io.codesmith.doc_to_fhir.domain;

public enum TriageOutcome {
    AUTO_APPROVED,
    HUMAN_APPROVED,
    NEEDS_REVIEW,
    REJECTED,
    FAILED_DLQ
}
