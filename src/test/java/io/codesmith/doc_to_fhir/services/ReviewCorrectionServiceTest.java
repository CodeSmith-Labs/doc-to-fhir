package io.codesmith.doc_to_fhir.services;

import ca.uhn.fhir.context.FhirContext;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.ObservationItem;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.PatientInfo;
import io.codesmith.doc_to_fhir.dto.ExtractionProvenance;
import io.codesmith.doc_to_fhir.dto.ReviewCorrections;
import io.codesmith.doc_to_fhir.dto.ReviewCorrections.ObservationFix;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Provenance;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ReviewCorrectionServiceTest {

    private final FhirContext ctx = FhirContext.forR4();
    private final ClinicalMapperService mapper = new ClinicalMapperService();
    private final ReviewCorrectionService service =
            new ReviewCorrectionService(ctx, new FhirValidationService(ctx));

    @Test
    void appliesPatientAndObservationCorrectionsAndClearsResolvedWarnings() {
        ClinicalExtractionResult input = new ClinicalExtractionResult(
                "LAB_REPORT", "2026-12-20", 0.92, List.of(),
                new PatientInfo("Jane Doe", null, "female", null),
                null,
                List.of(new ObservationItem("Glucose", "2345-7", 95, "mg/dL", "70 - 99", "N", null, 0.95)),
                List.of(),
                List.of()
        );
        Bundle bundle = mapper.toFhirBundle(input,
                new ExtractionProvenance("sha1", "lab.pdf", "medgemma", Instant.now()));
        String json = ctx.newJsonParser().encodeResourceToString(bundle);

        List<String> existingIssues = List.of(
                "[CLINICAL_WARNING] MISSING_MRN: Patient MRN is missing.",
                "[CLINICAL_WARNING] MISSING_DOB: Patient date of birth is missing.",
                "[CLINICAL_WARNING] FALLBACK_EFFECTIVE_DATE: Observation 'Glucose' missing its own effective_date; fell back to document_date."
        );

        ReviewCorrections corrections = new ReviewCorrections(
                "MRN-7788",
                "1990-05-14",
                List.of(new ObservationFix(null, "Glucose", "2026-12-19", null, "98"))
        );

        ReviewCorrectionService.CorrectionOutcome outcome =
                service.applyCorrections(json, "default", "Intake Nurse", corrections, existingIssues);

        assertTrue(outcome.valid());
        assertTrue(outcome.remainingIssues().isEmpty(), () -> "Leftover: " + outcome.remainingIssues());
        assertTrue(outcome.updatedFields().containsAll(List.of("patient.mrn", "patient.dob", "observation.date", "observation.value")));
        assertEquals(4, outcome.changes().size());
        assertTrue(outcome.changes().stream().anyMatch(c ->
                "patient.mrn".equals(c.field()) && c.before() == null && "MRN-7788".equals(c.after())));
        assertTrue(outcome.changes().stream().anyMatch(c ->
                "patient.dob".equals(c.field()) && c.before() == null && "1990-05-14".equals(c.after())));
        assertTrue(outcome.changes().stream().anyMatch(c ->
                "observation.date".equals(c.field()) && "Glucose".equals(c.target())
                        && "2026-12-20 (fallback)".equals(c.before()) && "2026-12-19".equals(c.after())));
        assertTrue(outcome.changes().stream().anyMatch(c ->
                "observation.value".equals(c.field()) && "Glucose".equals(c.target())
                        && "95".equals(c.before()) && "98".equals(c.after())));

        Bundle updated = ctx.newJsonParser().parseResource(Bundle.class, outcome.updatedBundleJson());
        Patient p = updated.getEntry().stream().map(e -> e.getResource())
                .filter(Patient.class::isInstance).map(Patient.class::cast).findFirst().orElseThrow();
        assertEquals("MRN-7788", p.getIdentifierFirstRep().getValue());
        assertEquals("1990-05-14", p.getBirthDateElement().getValueAsString());

        Observation glucose = updated.getEntry().stream().map(e -> e.getResource())
                .filter(Observation.class::isInstance).map(Observation.class::cast).findFirst().orElseThrow();
        assertEquals("2026-12-19", glucose.getEffectiveDateTimeType().getValueAsString());
        assertEquals(98, glucose.getValueQuantity().getValue().intValue());

        Provenance prov = updated.getEntry().stream().map(e -> e.getResource())
                .filter(Provenance.class::isInstance).map(Provenance.class::cast).findFirst().orElseThrow();
        assertTrue(prov.getAgent().stream().anyMatch(a -> "Intake Nurse".equals(a.getWho().getDisplay())));
    }

    @Test
    void rejectsFutureDobCorrection() {
        ClinicalExtractionResult input = new ClinicalExtractionResult(
                "LAB_REPORT", "2026-12-20", 0.92, List.of(),
                new PatientInfo("Jane Doe", null, "female", "MRN-1"),
                null, List.of(), List.of(), List.of()
        );
        String json = ctx.newJsonParser().encodeResourceToString(mapper.toFhirBundle(input));
        String tomorrow = LocalDate.now().plusDays(1).toString();
        ReviewCorrections bad = new ReviewCorrections(null, tomorrow, List.of());

        assertThrows(IllegalArgumentException.class,
                () -> service.applyCorrections(json, "default", "reviewer", bad, List.of()));
    }
}
