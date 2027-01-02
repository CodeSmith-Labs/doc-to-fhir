package io.codesmith.doc_to_fhir.services;

import ca.uhn.fhir.context.FhirContext;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.ConditionItem;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.MedicationItem;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.ObservationItem;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.PatientInfo;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.ProviderInfo;
import io.codesmith.doc_to_fhir.dto.ExtractionProvenance;
import io.codesmith.doc_to_fhir.dto.ValidationReport;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.DomainResource;
import org.hl7.fhir.r4.model.Duration;
import org.hl7.fhir.r4.model.MedicationStatement;
import org.hl7.fhir.r4.model.Narrative;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Organization;
import org.hl7.fhir.r4.model.PractitionerRole;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.StringType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ClinicalMapperServiceTest {

    private final ClinicalMapperService mapper = new ClinicalMapperService();
    private final FhirValidationService validator = new FhirValidationService(FhirContext.forR4());

    @Test
    void mapsMultipleBpPanelsCodingSafetyFacilityAndStructuredDosageAndValidates() {
        ClinicalExtractionResult input = new ClinicalExtractionResult(
                "LAB_REPORT",
                "2026-12-20",
                0.92,
                List.of(),
                new PatientInfo("Jane Doe", "1985-04-12", "female", "MRN-99"),
                new ProviderInfo("Dr. Bob", "City Medical Center", "1234567890"),
                List.of(
                        new ObservationItem("Systolic blood pressure", null, 120, "mmHg", null, null, "2026-12-19", 0.9),
                        new ObservationItem("Diastolic blood pressure", null, 80, "mmHg", null, null, "2026-12-19", 0.9),
                        new ObservationItem("Systolic blood pressure", null, 130, "mmHg", null, "H", "2026-12-20", 0.9),
                        new ObservationItem("Diastolic blood pressure", null, 85, "mmHg", null, "H", "2026-12-20", 0.9),
                        new ObservationItem("Systolic blood pressure", null, "unable to obtain", "mmHg", null, null, "2026-12-21", 0.5),
                        new ObservationItem("Glucose", "2345-7", 98, "mg/dL", "70 - 99", "N", "2026-12-20", 0.95),
                        new ObservationItem("eGFR", "98979-8", 62, "mL/min/1.73m2", ">= 60", "N", "2026-12-20", 0.95),
                        new ObservationItem("WBC", null, 8.4, "10^3/uL", null, null, "2026-12-20", 0.95),
                        new ObservationItem("RBC", null, 4.5, "10^6/uL", null, null, "2026-12-20", 0.95),
                        new ObservationItem("NT-proBNP", null, 1850, "pg/mL", null, "H", "2026-12-20", 0.95),
                        new ObservationItem("Troponin I (High Sensitivity)", null, 24, "ng/L", null, "H", "2026-12-20", 0.95),
                        new ObservationItem("TSH", null, 2.1, "uIU/mL", null, null, "2026-12-20", 0.95),
                        new ObservationItem("Heart Rate", null, 92, "bpm", null, null, "2026-12-20", 0.95),
                        new ObservationItem("Urine Protein", null, "1+", null, null, null, "2026-12-20", 0.95),
                        new ObservationItem("Transthoracic Echocardiogram (TTE)", null, "38%", null, null, "N", "2026-12-22", 0.9),
                        new ObservationItem("LVEF", null, "38%", null, null, "N", "2026-12-22", 0.9),
                        new ObservationItem("QTc", null, 452, "ms", null, null, "2026-12-21", 0.9),
                        new ObservationItem("Blood Culture", null, "No growth at 48 hours", null, null, null, "2026-12-21", 0.9),
                        new ObservationItem("Chest Radiograph (PA & Lateral)", null, "Mild vascular congestion", null, null, null, "2026-12-21", 0.9),
                        new ObservationItem("12-Lead Electrocardiogram (ECG)", null, "Sinus rhythm", null, null, null, "2026-12-21", 0.9),
                        new ObservationItem("General Appearance", null, "Alert and oriented", null, null, null, "2026-12-21", 0.9),
                        new ObservationItem("Mitral regurgitation", null, "Mild", null, null, null, "2026-12-22", 0.9),
                        new ObservationItem("Sinus rhythm", null, "Regular", null, null, null, "2026-12-21", 0.9),
                        new ObservationItem("Custom Panel", "LOC123", 42, "widgets/mL", ">= 10", null, "2026-12-20", 0.85)
                ),
                List.of(
                        new ConditionItem("Type 2 diabetes", "E11.9", "active", "2020-01-10", 0.9),
                        new ConditionItem("Mystery", null, "bogus_status", null, 0.4),
                        new ConditionItem("Progressive exertional dyspnea", null, "active", null, 0.9),
                        new ConditionItem("Bilateral lower-extremity edema", null, "active", null, 0.9),
                        new ConditionItem("Elevated home blood pressure readings", null, "active", null, 0.9)
                ),
                List.of(
                        new MedicationItem("Metformin", "500 mg", "PO", "BID", "active", 0.95),
                        new MedicationItem("Azithromycin", "500 mg", "PO", "QD for 5 days", "completed", 0.95),
                        new MedicationItem("Potassium Chloride", "20 mEq", "PO", "BID (inpatient repletion)", "completed", 0.95)
                )
        );

        ExtractionProvenance prov = new ExtractionProvenance(
                "abc123def456", "hospital-packet.pdf", "medgemma2:e4b-nvfp4", Instant.parse("2026-12-29T06:00:00Z"));
        Bundle bundle = mapper.toFhirBundle(input, prov);

        long orgCount = bundle.getEntry().stream().filter(e -> e.getResource() instanceof Organization).count();
        long roleCount = bundle.getEntry().stream().filter(e -> e.getResource() instanceof PractitionerRole).count();
        assertEquals(1, orgCount);
        assertEquals(1, roleCount);

        List<Observation> bpPanels = bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(Observation.class::isInstance)
                .map(Observation.class::cast)
                .filter(o -> o.getCode().hasCoding() && "85354-9".equals(o.getCode().getCodingFirstRep().getCode()))
                .toList();
        assertEquals(3, bpPanels.size());
        assertInstanceOf(StringType.class, bpPanels.get(2).getComponentFirstRep().getValue());

        Observation glucose = bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(Observation.class::isInstance)
                .map(Observation.class::cast)
                .filter(o -> "Glucose".equals(o.getCode().getText()))
                .findFirst().orElseThrow();
        assertEquals("http://loinc.org", glucose.getCode().getCodingFirstRep().getSystem());
        assertEquals("http://unitsofmeasure.org", ((Quantity) glucose.getValue()).getSystem());

        Observation custom = bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(Observation.class::isInstance)
                .map(Observation.class::cast)
                .filter(o -> "Custom Panel".equals(o.getCode().getText()))
                .findFirst().orElseThrow();
        assertNotEquals("http://loinc.org", custom.getCode().getCodingFirstRep().getSystem());
        assertNull(((Quantity) custom.getValue()).getSystem());
        assertEquals("widgets/mL", ((Quantity) custom.getValue()).getUnit());

        List<Condition> conditions = bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(Condition.class::isInstance)
                .map(Condition.class::cast)
                .toList();
        assertEquals("active", conditions.get(0).getClinicalStatus().getCodingFirstRep().getCode());
        assertFalse(conditions.get(1).hasClinicalStatus());

        MedicationStatement med = bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(MedicationStatement.class::isInstance)
                .map(MedicationStatement.class::cast)
                .findFirst().orElseThrow();
        assertEquals("BID", med.getDosageFirstRep().getTiming().getCode().getText());
        assertEquals("mg", med.getDosageFirstRep().getDoseAndRateFirstRep().getDoseQuantity().getCode());

        assertTrue(bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(DomainResource.class::isInstance)
                .map(DomainResource.class::cast)
                .allMatch(r -> r.hasText() && r.getText().getStatus() == Narrative.NarrativeStatus.GENERATED));

        Observation egfr = bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(Observation.class::isInstance)
                .map(Observation.class::cast)
                .filter(o -> "eGFR".equals(o.getCode().getText()))
                .findFirst().orElseThrow();
        assertEquals("mL/min/{1.73_m2}", ((Quantity) egfr.getValue()).getCode());
        assertEquals("mL/min/{1.73_m2}", ((Quantity) egfr.getValue()).getUnit());

        // UCUM coverage checks
        assertEquals("10*3/uL", ((Quantity) findObs(bundle, "WBC").getValue()).getCode());
        assertEquals("10*6/uL", ((Quantity) findObs(bundle, "RBC").getValue()).getCode());
        assertEquals("pg/mL", ((Quantity) findObs(bundle, "NT-proBNP").getValue()).getCode());
        assertEquals("ng/L", ((Quantity) findObs(bundle, "Troponin I (High Sensitivity)").getValue()).getCode());
        assertEquals("u[IU]/mL", ((Quantity) findObs(bundle, "TSH").getValue()).getCode());

        // Vital & urinalysis canonical LOINC + standardized display casing
        Observation hr = findObsByLoinc(bundle, "8867-4");
        assertEquals("Heart rate", hr.getCode().getText());
        assertEquals("5804-0", findObsByLoinc(bundle, "5804-0").getCode().getCodingFirstRep().getCode());

        // Imaging / Procedure categories + reduced LVEF safety guard + LVEF Quantity + QTc + Blood Culture
        Observation tte = findObs(bundle, "Transthoracic Echocardiogram (TTE)");
        assertEquals("imaging", tte.getCategoryFirstRep().getCodingFirstRep().getCode());
        assertFalse(tte.hasInterpretation(), "Reduced LVEF (38%) must not carry bogus 'N' interpretation");

        Observation lvef = findObsByLoinc(bundle, "10230-1");
        assertEquals("imaging", lvef.getCategoryFirstRep().getCodingFirstRep().getCode());
        assertInstanceOf(Quantity.class, lvef.getValue());
        assertEquals("%", ((Quantity) lvef.getValue()).getCode());
        assertEquals(38, ((Quantity) lvef.getValue()).getValue().intValue());
        assertFalse(lvef.hasInterpretation());

        Observation qtc = findObsByLoinc(bundle, "8636-3");
        assertEquals("procedure", qtc.getCategoryFirstRep().getCodingFirstRep().getCode());
        assertEquals("ms", ((Quantity) qtc.getValue()).getCode());

        assertEquals("600-7", findObsByLoinc(bundle, "600-7").getCode().getCodingFirstRep().getCode());

        assertEquals("imaging", findObs(bundle, "Chest Radiograph (PA & Lateral)").getCategoryFirstRep().getCodingFirstRep().getCode());
        assertEquals("procedure", findObs(bundle, "12-Lead Electrocardiogram (ECG)").getCategoryFirstRep().getCodingFirstRep().getCode());
        assertEquals("exam", findObs(bundle, "General Appearance").getCategoryFirstRep().getCodingFirstRep().getCode());
        assertEquals("imaging", findObs(bundle, "Mitral regurgitation").getCategoryFirstRep().getCodingFirstRep().getCode());
        assertEquals("procedure", findObs(bundle, "Sinus rhythm").getCategoryFirstRep().getCodingFirstRep().getCode());

        // Un-coded symptom conditions enriched with ICD-10-CM
        assertEquals("R06.02", findCondition(bundle, "Progressive exertional dyspnea").getCode().getCodingFirstRep().getCode());
        assertEquals("R60.0", findCondition(bundle, "Bilateral lower-extremity edema").getCode().getCodingFirstRep().getCode());
        assertEquals("R03.0", findCondition(bundle, "Elevated home blood pressure readings").getCode().getCodingFirstRep().getCode());

        // Potassium Chloride dosage UCUM + RxNorm + note extracted from timing
        MedicationStatement kcl = bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(MedicationStatement.class::isInstance)
                .map(MedicationStatement.class::cast)
                .filter(m -> "Potassium Chloride".equals(m.getMedicationCodeableConcept().getText()))
                .findFirst().orElseThrow();
        assertEquals("meq", kcl.getDosageFirstRep().getDoseAndRateFirstRep().getDoseQuantity().getCode());
        assertEquals("8591", kcl.getMedicationCodeableConcept().getCodingFirstRep().getCode());
        assertEquals("BID", kcl.getDosageFirstRep().getTiming().getCode().getText());
        assertEquals("inpatient repletion", kcl.getNoteFirstRep().getText());

        // Azithromycin RxNorm + structured boundsDuration from "QD for 5 days"
        MedicationStatement azithro = bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(MedicationStatement.class::isInstance)
                .map(MedicationStatement.class::cast)
                .filter(m -> "Azithromycin".equals(m.getMedicationCodeableConcept().getText()))
                .findFirst().orElseThrow();
        assertEquals("18631", azithro.getMedicationCodeableConcept().getCodingFirstRep().getCode());
        assertEquals("QD", azithro.getDosageFirstRep().getTiming().getCode().getText());
        Duration bounds = azithro.getDosageFirstRep().getTiming().getRepeat().getBoundsDuration();
        assertEquals(5, bounds.getValue().intValue());
        assertEquals("d", bounds.getCode());

        // Provenance resource linked to all other entries
        Provenance provenance = bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(Provenance.class::isInstance)
                .map(Provenance.class::cast)
                .findFirst().orElseThrow();
        assertEquals("abc123def456", provenance.getEntityFirstRep().getWhat().getIdentifier().getValue());
        assertEquals(bundle.getEntry().size() - 1, provenance.getTarget().size());

        ValidationReport report = validator.validate(bundle);
        assertTrue(report.valid(), () -> "Expected valid bundle, got: " + report.issues());
        assertTrue(report.issues().isEmpty(), () -> "Expected zero warnings/issues, got: " + report.issues());
    }

    private Observation findObsByLoinc(Bundle bundle, String loincCode) {
        return bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(Observation.class::isInstance)
                .map(Observation.class::cast)
                .filter(o -> o.getCode().getCoding().stream().anyMatch(c -> loincCode.equals(c.getCode())))
                .findFirst().orElseThrow();
    }

    private Condition findCondition(Bundle bundle, String text) {
        return bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(Condition.class::isInstance)
                .map(Condition.class::cast)
                .filter(c -> text.equals(c.getCode().getText()))
                .findFirst().orElseThrow();
    }

    private Observation findObs(Bundle bundle, String text) {
        return bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(Observation.class::isInstance)
                .map(Observation.class::cast)
                .filter(o -> text.equals(o.getCode().getText()))
                .findFirst().orElseThrow();
    }

    @Test
    void stillWarnsOnUnknownNonAllowListedCodeSystem() {
        ClinicalExtractionResult input = new ClinicalExtractionResult(
                "LAB_REPORT", "2026-12-20", 0.9, List.of(),
                new PatientInfo("Jane Doe", "1985-04-12", "female", "MRN-1"),
                null,
                List.of(new ObservationItem("Custom", "X1", 10, "mg/dL", null, null, "2026-12-20", 0.9)),
                List.of(),
                List.of()
        );
        Bundle bundle = mapper.toFhirBundle(input);
        Observation obs = bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(Observation.class::isInstance)
                .map(Observation.class::cast)
                .findFirst().orElseThrow();
        obs.getCode().getCodingFirstRep().setSystem("http://example.invalid/typo-system");

        ValidationReport report = validator.validate(bundle);
        assertTrue(report.issues().stream().anyMatch(i -> i.contains("typo-system")),
                () -> "Expected warning for unknown system, got: " + report.issues());
    }
}
