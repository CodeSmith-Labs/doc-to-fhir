package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.ConditionItem;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.MedicationItem;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.ObservationItem;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.PatientInfo;
import io.codesmith.doc_to_fhir.dto.ClinicalSanityReport;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ClinicalSanityValidatorTest {

    private final ClinicalSanityValidator validator = new ClinicalSanityValidator();

    @Test
    void rejectsFutureDobImpossibleBpHeartRateSpo2AndNegativeLabs() {
        String tomorrow = LocalDate.now().plusDays(1).toString();
        ClinicalExtractionResult bad = new ClinicalExtractionResult(
                "LAB_REPORT", "2026-12-20", 0.9, List.of(),
                new PatientInfo("Test Patient", tomorrow, "male", "MRN-1"),
                null,
                List.of(
                        new ObservationItem("Systolic blood pressure", null, 80, "mmHg", null, null, "2026-12-20", 0.9),
                        new ObservationItem("Diastolic blood pressure", null, 110, "mmHg", null, null, "2026-12-20", 0.9),
                        new ObservationItem("Heart rate", null, 350, "bpm", null, null, "2026-12-20", 0.9),
                        new ObservationItem("SpO2", null, 108, "%", null, null, "2026-12-20", 0.9),
                        new ObservationItem("Glucose", "2345-7", -5, "mg/dL", null, null, "2026-12-20", 0.9)
                ),
                List.of(),
                List.of()
        );

        ClinicalSanityReport report = validator.validate(bad);
        assertTrue(report.hasRejects());
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("FUTURE_DOB")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("INVALID_BP_PAIR")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("IMPOSSIBLE_HEART_RATE")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("IMPOSSIBLE_SPO2")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("NEGATIVE_LAB_VALUE")));
    }

    @Test
    void warnsOnMissingMrnDobFallbackDateEgfrUnitAndUncodedLab() {
        ClinicalExtractionResult warn = new ClinicalExtractionResult(
                "LAB_REPORT", "2026-12-20", 0.9, List.of(),
                new PatientInfo("Test Patient", null, "female", null),
                null,
                List.of(
                        new ObservationItem("eGFR", "98979-8", 65, "mg/dL", null, null, null, 0.9),
                        new ObservationItem("Mystery Biomarker", null, 42, "U/L", null, null, "2026-12-20", 0.9)
                ),
                List.of(),
                List.of()
        );

        ClinicalSanityReport report = validator.validate(warn);
        assertFalse(report.hasRejects());
        assertTrue(report.hasWarnings());
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("MISSING_MRN")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("MISSING_DOB")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("FALLBACK_EFFECTIVE_DATE")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("EGFR_UNIT_MISMATCH")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("UNCODED_OBSERVATION") && m.contains("Mystery Biomarker")));
    }

    @Test
    void allowsNarrativeExamEchoAndEcgFindingsWithoutFalsePositives() {
        ClinicalExtractionResult packet = new ClinicalExtractionResult(
                "DISCHARGE_SUMMARY", "2026-12-26", 0.99, List.of(),
                new PatientInfo("Arthur D. Kensington", "1962-11-08", "male", "904812"),
                null,
                List.of(
                        new ObservationItem("General Appearance", null, "Alert, mild distress", null, null, null, "2026-12-21", 0.98),
                        new ObservationItem("Cardiovascular", null, "Regular rate and rhythm", null, null, null, "2026-12-21", 0.98),
                        new ObservationItem("Pulmonary", null, "Bibasilar crackles", null, null, null, "2026-12-21", 0.98),
                        new ObservationItem("Extremities", null, "1+ pitting edema", null, null, null, "2026-12-21", 0.98),
                        new ObservationItem("Neurologic", null, "Alert and oriented x3", null, null, null, "2026-12-21", 0.98),
                        new ObservationItem("Left ventricular cavity size", null, "Mildly dilated", null, null, null, "2026-12-22", 0.98),
                        new ObservationItem("Mitral regurgitation", null, "Mild-to-moderate", null, null, null, "2026-12-22", 0.98),
                        new ObservationItem("Tricuspid regurgitation", null, "Mild", null, null, null, "2026-12-22", 0.98),
                        new ObservationItem("Sinus rhythm", null, "Normal sinus rhythm", null, null, null, "2026-12-21", 0.98)
                ),
                List.of(new ConditionItem("Essential hypertension", "I10", "active", "2018-03-01", 0.98)),
                List.of(new MedicationItem("Furosemide", "40 mg", "PO", "QD", "active", 0.98))
        );

        ClinicalSanityReport report = validator.validate(packet);
        assertFalse(report.hasRejects(), () -> "Unexpected rejects: " + report.messages());
        assertFalse(report.hasWarnings(), () -> "Unexpected warnings: " + report.messages());
    }

    @Test
    void strictlyValidatesNumericObservationsCodesDatesAndDocTypeCompleteness() {
        ClinicalExtractionResult bad = new ClinicalExtractionResult(
                "PRESCRIPTION", "2026-12-20", 0.9, List.of(),
                new PatientInfo("Test Patient", "1850-01-01", "male", "MRN-9"),
                null,
                List.of(
                        new ObservationItem("Pulmonary Artery Pressure", null, 45, "mmHg", null, null, "1849-01-01", 0.9),
                        new ObservationItem("LVEF", null, 110, "%", null, null, "2026-12-20", 0.9),
                        new ObservationItem("QTc", null, 950, "ms", null, null, "2026-12-20", 0.9),
                        new ObservationItem("Potassium", "2823-3", 15, "mmol/L", null, null, "2026-12-20", 0.9)
                ),
                List.of(new ConditionItem("Bad Code", "99999", "bogus", "2026-12-20", 0.9)),
                List.of(new MedicationItem("Furosemide", "-40 mg", "PO", "QD", "active", 0.9))
        );

        ClinicalSanityReport report = validator.validate(bad);
        assertTrue(report.hasRejects());
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("IMPLAUSIBLE_DOB")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("OBSERVATION_BEFORE_DOB")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("UNCODED_OBSERVATION") && m.contains("Pulmonary Artery Pressure")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("IMPOSSIBLE_LVEF")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("IMPOSSIBLE_QTC")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("IMPOSSIBLE_POTASSIUM")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("INVALID_ICD10_FORMAT")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("INVALID_CONDITION_STATUS")));
        assertTrue(report.messages().stream().anyMatch(m -> m.contains("NEGATIVE_MEDICATION_DOSE")));

        ClinicalExtractionResult emptyRx = new ClinicalExtractionResult(
                "PRESCRIPTION", "2026-12-20", 0.9, List.of(),
                new PatientInfo("Test Patient", "1990-01-01", "male", "MRN-9"),
                null,
                List.of(new ObservationItem("Heart rate", null, 72, "bpm", null, null, "2026-12-20", 0.9)),
                List.of(),
                List.of()
        );
        assertTrue(validator.validate(emptyRx).messages().stream().anyMatch(m -> m.contains("MISSING_MEDICATIONS")));

        ClinicalExtractionResult emptyLab = new ClinicalExtractionResult(
                "LAB_REPORT", "2026-12-20", 0.9, List.of(),
                new PatientInfo("Test Patient", "1990-01-01", "male", "MRN-9"),
                null,
                List.of(),
                List.of(new ConditionItem("HTN", "I10", "active", null, 0.9)),
                List.of()
        );
        assertTrue(validator.validate(emptyLab).messages().stream().anyMatch(m -> m.contains("MISSING_LAB_OBSERVATIONS")));
    }
}
