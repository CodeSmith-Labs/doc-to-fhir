package io.codesmith.doc_to_fhir.dto;

import java.util.List;

public record ClinicalSanityReport(List<Finding> findings) {

    public ClinicalSanityReport {
        findings = findings == null ? List.of() : List.copyOf(findings);
    }

    public boolean hasRejects() {
        return findings.stream().anyMatch(f -> f.severity() == Severity.REJECT);
    }

    public boolean hasWarnings() {
        return findings.stream().anyMatch(f -> f.severity() == Severity.WARNING);
    }

    public List<String> messages() {
        return findings.stream()
                .map(f -> "[CLINICAL_%s] %s: %s".formatted(f.severity(), f.code(), f.message()))
                .toList();
    }

    public enum Severity {
        WARNING,
        REJECT
    }

    public record Finding(Severity severity, String code, String message) {}
}
