package io.codesmith.doc_to_fhir.dto;

import io.codesmith.doc_to_fhir.domain.ReviewAction;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record ReviewDecisionRequest(
        @NotNull ReviewAction action,
        @Size(max = 1000) String note,
        @Size(max = 128) String reviewer,
        @Valid ReviewCorrections corrections
) {
    public ReviewDecisionRequest(ReviewAction action, String note, String reviewer) {
        this(action, note, reviewer, null);
    }
}
