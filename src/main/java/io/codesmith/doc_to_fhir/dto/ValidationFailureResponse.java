package io.codesmith.doc_to_fhir.dto;

import java.util.List;

public record ValidationFailureResponse(
        boolean valid,
        List<String> issues,
        double confidence,
        List<String> warnings
) {}
