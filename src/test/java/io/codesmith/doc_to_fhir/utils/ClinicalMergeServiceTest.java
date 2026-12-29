package io.codesmith.doc_to_fhir.utils;

import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.ConditionItem;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.MedicationItem;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.ObservationItem;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.PatientInfo;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.ProviderInfo;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ClinicalMergeServiceTest {

    @Test
    void prefersFirstNonBlankAndNormalizesDedupeKeys() {
        ClinicalExtractionResult page1 = new ClinicalExtractionResult(
                "   ",
                "2026-12-20",
                0.9,
                List.of("  smudged line  ", " "),
                new PatientInfo("  ", "1980-01-01", null, "MRN-1"),
                new ProviderInfo(null, "General Hospital", null),
                List.of(
                        new ObservationItem("Glucose", null, 95, "mg/dL", null, null, "2026-12-20", 0.9),
                        new ObservationItem("Glucose", null, 95, "mmol/L", null, null, "2026-12-20", 0.9)
                ),
                List.of(new ConditionItem("Hypertension", "I10", "active", null, 0.9)),
                List.of(new MedicationItem("Metformin", "500 mg", "PO", "BID", "active", 0.9))
        );

        ClinicalExtractionResult page2 = new ClinicalExtractionResult(
                "LAB_REPORT",
                "2026-12-19",
                0.7,
                List.of("smudged line", "page 2 note"),
                new PatientInfo("John Smith", "1981-02-02", "male", "MRN-2"),
                new ProviderInfo("Dr. Alice", "Other Clinic", "1234567890"),
                List.of(
                        new ObservationItem("  glucose ", null, "95", "mg/dl", null, null, "2026-12-20", 0.8)
                ),
                List.of(new ConditionItem("hypertension", "i10", "active", null, 0.8)),
                List.of(
                        new MedicationItem("metformin", "500 mg", "po", "bid", "active", 0.8),
                        new MedicationItem("Metformin", "500 mg", "IV", "BID", "active", 0.8)
                )
        );

        ClinicalExtractionResult merged = ClinicalMergeService.merge(List.of(page1, page2));
        assertEquals("LAB_REPORT", merged.documentType());
        assertEquals("2026-12-20", merged.documentDate());
        assertEquals("John Smith", merged.patient().fullName());
        assertEquals("1980-01-01", merged.patient().dob());
        assertEquals("male", merged.patient().gender());
        assertEquals("Dr. Alice", merged.provider().name());
        assertEquals("General Hospital", merged.provider().facility());
        assertEquals(2, merged.observations().size());
        assertEquals(1, merged.conditions().size());
        assertEquals(1, merged.medications().size());
        assertEquals(0.8, merged.confidence(), 0.0001);
        assertEquals(List.of("smudged line", "page 2 note"), merged.warnings());
    }

    @Test
    void rejectsEmptyList() {
        assertThrows(IllegalArgumentException.class, () -> ClinicalMergeService.merge(List.of()));
    }

    @Test
    void mergesDuplicateConditionsPreferringCodedAndResolvedStatusAndDropsDrugClassPlaceholders() {
        ClinicalExtractionResult narrative = new ClinicalExtractionResult(
                "DISCHARGE_SUMMARY", "2026-12-21", 0.85, List.of(),
                new PatientInfo("Arthur D. Kensington", "1962-11-08", "male", "904812"),
                null,
                List.of(),
                List.of(
                        new ConditionItem("acute-on-chronic decompensated heart failure", null, "active", null, 0.8),
                        new ConditionItem("ischemic heart disease", null, "active", null, 0.8),
                        new ConditionItem("Coronary artery disease", null, "active", null, 0.8),
                        new ConditionItem("hypertension", null, "active", null, 0.8),
                        new ConditionItem("type 2 diabetes mellitus", null, "active", null, 0.8),
                        new ConditionItem("chronic kidney disease stage 3b", null, "active", null, 0.8),
                        new ConditionItem("mild community-acquired pneumonia", null, "active", null, 0.8),
                        new ConditionItem("Mild hypokalemia", null, "active", null, 0.8)
                ),
                List.of(
                        new MedicationItem("Furosemide", "adjusted outpatient maintenance dose", null, null, "active", 0.7),
                        new MedicationItem("Beta-blocker", null, null, null, "active", 0.7),
                        new MedicationItem("ACE inhibitor", null, null, null, "active", 0.7),
                        new MedicationItem("intravenous loop diuretics", null, "IV", null, "active", 0.7),
                        new MedicationItem("empiric oral/IV antimicrobial therapy", null, null, null, "active", 0.7)
                )
        );

        ClinicalExtractionResult coded = new ClinicalExtractionResult(
                "DISCHARGE_SUMMARY", "2026-12-26", 0.95, List.of(),
                null, null, List.of(),
                List.of(
                        new ConditionItem("Acute on chronic systolic heart failure", "I50.23", "active", null, 0.95),
                        new ConditionItem("Atherosclerotic heart disease of native coronary artery", "I25.10", "active", null, 0.95),
                        new ConditionItem("Essential (primary) hypertension", "I10", "active", null, 0.95),
                        new ConditionItem("Type 2 diabetes mellitus with diabetic chronic kidney disease", "E11.22", "active", null, 0.95),
                        new ConditionItem("Chronic kidney disease, stage 3b", "N18.32", "active", null, 0.95),
                        new ConditionItem("Community-acquired pneumonia, right lower lobe", "J18.9", "resolved", null, 0.95),
                        new ConditionItem("Pneumonia", null, "resolved", null, 0.8),
                        new ConditionItem("Mild hypokalemia, resolved with repletion", "E87.6", "resolved", null, 0.95)
                ),
                List.of(
                        new MedicationItem("Furosemide", "40 mg", "PO", "QD (once daily)", "active", 0.95),
                        new MedicationItem("Carvedilol", "12.5 mg", "PO", "BID", "active", 0.95),
                        new MedicationItem("Lisinopril", "10 mg", "PO", "QD", "active", 0.95),
                        new MedicationItem("Azithromycin", "500 mg", "PO", "QD", "completed", 0.95)
                )
        );

        ClinicalExtractionResult merged = ClinicalMergeService.merge(List.of(narrative, coded));

        assertEquals(7, merged.conditions().size());
        assertTrue(merged.conditions().stream().allMatch(c -> c.printedIcd10() != null));
        assertEquals("resolved", merged.conditions().stream()
                .filter(c -> "J18.9".equals(c.printedIcd10())).findFirst().orElseThrow().clinicalStatus());
        assertEquals("resolved", merged.conditions().stream()
                .filter(c -> "E87.6".equals(c.printedIcd10())).findFirst().orElseThrow().clinicalStatus());

        assertEquals(4, merged.medications().size());
        MedicationItem furosemide = merged.medications().stream()
                .filter(m -> "Furosemide".equals(m.name())).findFirst().orElseThrow();
        assertEquals("40 mg", furosemide.dose());
        assertEquals("PO", furosemide.route());
    }
}
