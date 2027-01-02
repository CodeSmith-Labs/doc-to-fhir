package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.config.ExtractionProperties;
import io.codesmith.doc_to_fhir.domain.JobStatus;
import io.codesmith.doc_to_fhir.domain.TriageOutcome;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import io.codesmith.doc_to_fhir.dto.ClinicalSanityReport;
import io.codesmith.doc_to_fhir.dto.ClinicalSanityReport.Finding;
import io.codesmith.doc_to_fhir.dto.ClinicalSanityReport.Severity;
import io.codesmith.doc_to_fhir.dto.ValidationReport;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TriageServiceTest {

    private final TriageService service = new TriageService(new ExtractionProperties());
    private final ClinicalExtractionResult clean = new ClinicalExtractionResult(
            "LAB_REPORT", "2026-12-20", 0.95, List.of(), null, null, List.of(), List.of(), List.of());

    @Test
    void routesCleanBundleToAutoApproved() {
        TriageService.TriageDecision d = service.evaluate(clean, new ValidationReport(true, List.of()), new ClinicalSanityReport(List.of()));
        assertEquals(JobStatus.COMPLETED, d.status());
        assertEquals(TriageOutcome.AUTO_APPROVED, d.outcome());
    }

    @Test
    void routesWarningsToNeedsReview() {
        TriageService.TriageDecision d = service.evaluate(
                clean,
                new ValidationReport(true, List.of()),
                new ClinicalSanityReport(List.of(new Finding(Severity.WARNING, "MISSING_MRN", "Missing MRN")))
        );
        assertEquals(JobStatus.NEEDS_REVIEW, d.status());
        assertEquals(TriageOutcome.NEEDS_REVIEW, d.outcome());
    }

    @Test
    void routesFhirErrorsOrImpossibleClinicalValuesToRejected() {
        TriageService.TriageDecision d1 = service.evaluate(
                clean,
                new ValidationReport(false, List.of("[ERROR] invalid")),
                new ClinicalSanityReport(List.of())
        );
        assertEquals(JobStatus.REJECTED, d1.status());
        assertEquals(TriageOutcome.REJECTED, d1.outcome());

        TriageService.TriageDecision d2 = service.evaluate(
                clean,
                new ValidationReport(true, List.of()),
                new ClinicalSanityReport(List.of(new Finding(Severity.REJECT, "INVALID_BP_PAIR", "sys <= dia")))
        );
        assertEquals(JobStatus.REJECTED, d2.status());
        assertEquals(TriageOutcome.REJECTED, d2.outcome());
    }
}
