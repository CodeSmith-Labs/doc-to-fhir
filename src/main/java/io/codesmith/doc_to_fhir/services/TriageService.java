package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.config.ExtractionProperties;
import io.codesmith.doc_to_fhir.domain.JobStatus;
import io.codesmith.doc_to_fhir.domain.TriageOutcome;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import io.codesmith.doc_to_fhir.dto.ClinicalSanityReport;
import io.codesmith.doc_to_fhir.dto.ValidationReport;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * Deterministic confidence- and rule-based triage routing for extracted FHIR R4 Bundles.
 */
@Service
@RequiredArgsConstructor
public class TriageService {

    private final ExtractionProperties extractionProperties;

    public TriageDecision evaluate(ClinicalExtractionResult merged,
                                   ValidationReport fhirReport,
                                   ClinicalSanityReport sanityReport) {
        boolean hasFhirErrors = !fhirReport.valid() || fhirReport.issues().stream()
                .anyMatch(i -> i.startsWith("[ERROR]") || i.startsWith("[FATAL]"));
        boolean hasFhirWarnings = fhirReport.issues().stream()
                .anyMatch(i -> i.startsWith("[WARNING]"));

        if (hasFhirErrors || sanityReport.hasRejects()) {
            return new TriageDecision(JobStatus.REJECTED, TriageOutcome.REJECTED);
        }

        boolean needsReview = hasFhirWarnings
                || sanityReport.hasWarnings()
                || !merged.warnings().isEmpty()
                || merged.confidence() < extractionProperties.getAutoApproveConfidence();

        if (needsReview) {
            return new TriageDecision(JobStatus.NEEDS_REVIEW, TriageOutcome.NEEDS_REVIEW);
        }

        return new TriageDecision(JobStatus.COMPLETED, TriageOutcome.AUTO_APPROVED);
    }

    public record TriageDecision(JobStatus status, TriageOutcome outcome) {}
}
