package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import org.hl7.fhir.r4.model.*;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.UUID;

/**
 * Author: subramanyamadimulam
 * Date: 24/12/26
 */

@Service
public class ClinicalMapperService {

    private static final String LOINC_SYSTEM = "http://loinc.org";
    private static final String ICD10_SYSTEM = "http://hl7.org/fhir/sid/icd-10-cm";
    private static final String INTERPRETATION_SYSTEM =
            "http://terminology.hl7.org/CodeSystem/v3-ObservationInterpretation";
    private static final String CONDITION_CLINICAL_SYSTEM =
            "http://terminology.hl7.org/CodeSystem/condition-clinical";
    private static final String OBSERVATION_CATEGORY_SYSTEM =
            "http://terminology.hl7.org/CodeSystem/observation-category";
    private static final String UCUM_SYSTEM = "http://unitsofmeasure.org";
    private static final String NPI_SYSTEM = "http://hl7.org/fhir/sid/us-npi";

    /**
     * Maps a merged ClinicalExtractionResult into an HL7 FHIR R4 Collection Bundle.
     */
    public Bundle toFhirBundle(ClinicalExtractionResult result) {
        Bundle bundle = new Bundle();
        bundle.setId(UUID.randomUUID().toString());
        bundle.setType(Bundle.BundleType.COLLECTION);

        // 1. Patient
        Patient patient = mapPatient(result.patient());
        String patientFullUrl = "urn:uuid:" + patient.getId();
        addEntry(bundle, patientFullUrl, patient);

        // 2. Practitioner / Provider (optional)
        Reference providerRef = null;
        if (result.provider() != null && notBlank(result.provider().name())) {
            Practitioner practitioner = mapPractitioner(result.provider());
            String practitionerFullUrl = "urn:uuid:" + practitioner.getId();
            addEntry(bundle, practitionerFullUrl, practitioner);
            providerRef = new Reference(practitionerFullUrl).setDisplay(result.provider().name());
        }

        Reference patientRef = new Reference(patientFullUrl);
        if (result.patient() != null && notBlank(result.patient().fullName())) {
            patientRef.setDisplay(result.patient().fullName());
        }

        // 3. Observations (group BP systolic + diastolic into one US Core panel)
        ClinicalExtractionResult.ObservationItem systolic = null;
        ClinicalExtractionResult.ObservationItem diastolic = null;

        for (ClinicalExtractionResult.ObservationItem item : result.observations()) {
            String name = item.testName() == null ? "" : item.testName().toLowerCase(Locale.ROOT);
            if (name.contains("blood pressure") && name.contains("systolic")) {
                systolic = item;
            } else if (name.contains("blood pressure") && name.contains("diastolic")) {
                diastolic = item;
            } else {
                Observation obs = mapObservation(item, result.documentDate(), patientRef, providerRef);
                addEntry(bundle, "urn:uuid:" + obs.getId(), obs);
            }
        }

        if (systolic != null || diastolic != null) {
            Observation bpPanel = mapBloodPressurePanel(
                    systolic, diastolic, result.documentDate(), patientRef, providerRef);
            addEntry(bundle, "urn:uuid:" + bpPanel.getId(), bpPanel);
        }

        // 4. Conditions
        for (ClinicalExtractionResult.ConditionItem item : result.conditions()) {
            Condition cond = mapCondition(item, patientRef);
            addEntry(bundle, "urn:uuid:" + cond.getId(), cond);
        }

        // 5. Medications (MedicationStatement fits extracted summaries/lists well)
        for (ClinicalExtractionResult.MedicationItem item : result.medications()) {
            MedicationStatement med = mapMedication(item, patientRef);
            addEntry(bundle, "urn:uuid:" + med.getId(), med);
        }

        return bundle;
    }

    private Patient mapPatient(ClinicalExtractionResult.PatientInfo info) {
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID().toString());

        if (info == null) {
            return patient;
        }

        if (notBlank(info.fullName())) {
            HumanName name = patient.addName();
            name.setText(info.fullName());
            String[] parts = info.fullName().trim().split("\\s+");
            if (parts.length > 1) {
                name.setFamily(parts[parts.length - 1]);
                for (int i = 0; i < parts.length - 1; i++) {
                    name.addGiven(parts[i]);
                }
            } else {
                name.addGiven(parts[0]);
            }
        }

        if (notBlank(info.dob()) && isIsoDate(info.dob())) {
            patient.setBirthDateElement(new DateType(info.dob()));
        }

        if (notBlank(info.gender())) {
            patient.setGender(switch (info.gender().trim().toLowerCase(Locale.ROOT)) {
                case "male", "m" -> Enumerations.AdministrativeGender.MALE;
                case "female", "f" -> Enumerations.AdministrativeGender.FEMALE;
                case "other" -> Enumerations.AdministrativeGender.OTHER;
                default -> Enumerations.AdministrativeGender.UNKNOWN;
            });
        }

        if (notBlank(info.mrn())) {
            patient.addIdentifier()
                    .setSystem("https://vaultintake.codesmith.io/mrn")
                    .setValue(info.mrn());
        }

        return patient;
    }

    private Practitioner mapPractitioner(ClinicalExtractionResult.ProviderInfo info) {
        Practitioner practitioner = new Practitioner();
        practitioner.setId(UUID.randomUUID().toString());
        practitioner.addName().setText(info.name());

        if (notBlank(info.npi())) {
            practitioner.addIdentifier()
                    .setSystem(NPI_SYSTEM)
                    .setValue(info.npi());
        }

        return practitioner;
    }

    private Observation mapObservation(
            ClinicalExtractionResult.ObservationItem item,
            String documentDate,
            Reference patientRef,
            Reference providerRef) {

        Observation obs = new Observation();
        obs.setId(UUID.randomUUID().toString());
        obs.setStatus(Observation.ObservationStatus.FINAL);
        applyCategory(obs, isVitalSign(item));
        obs.setSubject(patientRef);

        if (providerRef != null) {
            obs.addPerformer(providerRef);
        }

        // Code (only add LOINC coding if explicitly printed on the document)
        CodeableConcept code = new CodeableConcept().setText(item.testName());
        if (notBlank(item.printedCode())) {
            code.addCoding()
                    .setSystem(LOINC_SYSTEM)
                    .setCode(item.printedCode().trim())
                    .setDisplay(item.testName());
        }
        obs.setCode(code);

        // Value: numeric Quantity (with UCUM) vs qualitative StringType
        String rawValue = item.valueAsText();
        if (notBlank(rawValue)) {
            BigDecimal numeric = tryParseDecimal(rawValue);
            if (numeric != null) {
                Quantity qty = new Quantity().setValue(numeric);
                if (notBlank(item.unit())) {
                    String trimmedUnit = item.unit().trim();
                    qty.setUnit(trimmedUnit);
                    qty.setSystem(UCUM_SYSTEM);
                    qty.setCode(toUcumCode(trimmedUnit));
                }
                obs.setValue(qty);
            } else {
                obs.setValue(new StringType(rawValue.trim()));
            }
        }

        // Reference range
        if (notBlank(item.referenceRange())) {
            obs.addReferenceRange().setText(normalizeReferenceRange(item.referenceRange()));
        }

        // Interpretation flag (H, L, N, A, HH, LL)
        if (notBlank(item.interpretation())) {
            obs.addInterpretation(new CodeableConcept()
                    .addCoding(new Coding()
                            .setSystem(INTERPRETATION_SYSTEM)
                            .setCode(item.interpretation().trim().toUpperCase(Locale.ROOT))));
        }

        // Effective date with deterministic fallback to document_date + provenance note
        String effectiveDate = notBlank(item.effectiveDate()) ? item.effectiveDate() : documentDate;
        if (notBlank(effectiveDate) && isIsoDateOrDateTime(effectiveDate)) {
            obs.setEffective(new DateTimeType(effectiveDate));
            if (!notBlank(item.effectiveDate())) {
                obs.addNote(new Annotation()
                        .setText("effectiveDateTime defaulted to document_date (" + effectiveDate + ")"));
            }
        }

        return obs;
    }

    private Observation mapBloodPressurePanel(
            ClinicalExtractionResult.ObservationItem systolic,
            ClinicalExtractionResult.ObservationItem diastolic,
            String documentDate,
            Reference patientRef,
            Reference providerRef) {

        Observation bp = new Observation();
        bp.setId(UUID.randomUUID().toString());
        bp.setStatus(Observation.ObservationStatus.FINAL);
        applyCategory(bp, true);
        bp.setSubject(patientRef);

        if (providerRef != null) {
            bp.addPerformer(providerRef);
        }

        // US Core Blood Pressure Panel LOINC 85354-9
        bp.setCode(new CodeableConcept()
                .setText("Blood pressure panel with all children optional")
                .addCoding(new Coding()
                        .setSystem(LOINC_SYSTEM)
                        .setCode("85354-9")
                        .setDisplay("Blood pressure panel with all children optional")));

        // Effective date with deterministic fallback to document_date + provenance note
        String itemDate = systolic != null && notBlank(systolic.effectiveDate())
                ? systolic.effectiveDate()
                : (diastolic != null && notBlank(diastolic.effectiveDate()) ? diastolic.effectiveDate() : null);

        String effectiveDate = notBlank(itemDate) ? itemDate : documentDate;
        if (notBlank(effectiveDate) && isIsoDateOrDateTime(effectiveDate)) {
            bp.setEffective(new DateTimeType(effectiveDate));
            if (!notBlank(itemDate)) {
                bp.addNote(new Annotation()
                        .setText("effectiveDateTime defaulted to document_date (" + effectiveDate + ")"));
            }
        }

        if (systolic != null) {
            addBpComponent(bp, "8480-6", "Systolic blood pressure", systolic);
        }
        if (diastolic != null) {
            addBpComponent(bp, "8462-4", "Diastolic blood pressure", diastolic);
        }

        return bp;
    }

    private void addBpComponent(
            Observation bp,
            String loincCode,
            String display,
            ClinicalExtractionResult.ObservationItem item) {

        Observation.ObservationComponentComponent comp = bp.addComponent();
        comp.setCode(new CodeableConcept()
                .setText(display)
                .addCoding(new Coding()
                        .setSystem(LOINC_SYSTEM)
                        .setCode(loincCode)
                        .setDisplay(display)));

        BigDecimal numeric = tryParseDecimal(item.valueAsText());
        if (numeric != null) {
            comp.setValue(new Quantity()
                    .setValue(numeric)
                    .setUnit("mmHg")
                    .setSystem(UCUM_SYSTEM)
                    .setCode("mm[Hg]"));
        }

        if (notBlank(item.interpretation())) {
            comp.addInterpretation(new CodeableConcept()
                    .addCoding(new Coding()
                            .setSystem(INTERPRETATION_SYSTEM)
                            .setCode(item.interpretation().trim().toUpperCase(Locale.ROOT))));
        }

        if (notBlank(item.referenceRange())) {
            comp.addReferenceRange().setText(normalizeReferenceRange(item.referenceRange()));
        }
    }

    private Condition mapCondition(ClinicalExtractionResult.ConditionItem item, Reference patientRef) {
        Condition cond = new Condition();
        cond.setId(UUID.randomUUID().toString());
        cond.setSubject(patientRef);

        CodeableConcept code = new CodeableConcept().setText(item.name());
        if (notBlank(item.printedIcd10())) {
            code.addCoding()
                    .setSystem(ICD10_SYSTEM)
                    .setCode(item.printedIcd10().trim())
                    .setDisplay(item.name());
        }
        cond.setCode(code);

        if (notBlank(item.clinicalStatus())) {
            cond.setClinicalStatus(new CodeableConcept()
                    .addCoding(new Coding()
                            .setSystem(CONDITION_CLINICAL_SYSTEM)
                            .setCode(item.clinicalStatus().trim().toLowerCase(Locale.ROOT))));
        }

        if (notBlank(item.onsetDate()) && isIsoDateOrDateTime(item.onsetDate())) {
            cond.setOnset(new DateTimeType(item.onsetDate()));
        }

        return cond;
    }

    private MedicationStatement mapMedication(ClinicalExtractionResult.MedicationItem item, Reference patientRef) {
        MedicationStatement med = new MedicationStatement();
        med.setId(UUID.randomUUID().toString());
        med.setSubject(patientRef);

        med.setStatus(switch (item.status() == null ? "" : item.status().trim().toLowerCase(Locale.ROOT)) {
            case "active" -> MedicationStatement.MedicationStatementStatus.ACTIVE;
            case "stopped" -> MedicationStatement.MedicationStatementStatus.STOPPED;
            case "completed" -> MedicationStatement.MedicationStatementStatus.COMPLETED;
            default -> MedicationStatement.MedicationStatementStatus.UNKNOWN;
        });

        med.setMedication(new CodeableConcept().setText(item.name()));

        StringBuilder sig = new StringBuilder();
        if (notBlank(item.dose())) sig.append(item.dose()).append(" ");
        if (notBlank(item.route())) sig.append(item.route()).append(" ");
        if (notBlank(item.frequency())) sig.append(item.frequency());

        if (!sig.isEmpty()) {
            Dosage dosage = med.addDosage().setText(sig.toString().trim());
            if (notBlank(item.route())) {
                dosage.setRoute(new CodeableConcept().setText(item.route().trim()));
            }
        }

        return med;
    }

    private boolean isVitalSign(ClinicalExtractionResult.ObservationItem item) {
        if (item.testName() == null) return false;
        String name = item.testName().toLowerCase(Locale.ROOT);
        return name.contains("blood pressure")
                || name.contains("heart rate")
                || name.contains("pulse")
                || name.contains("respiratory rate")
                || name.contains("temperature")
                || name.contains("spo2")
                || name.contains("oxygen saturation")
                || name.contains("body weight")
                || name.contains("body height")
                || name.contains("bmi");
    }

    private void applyCategory(Observation obs, boolean isVital) {
        String code = isVital ? "vital-signs" : "laboratory";
        String display = isVital ? "Vital Signs" : "Laboratory";
        obs.addCategory(new CodeableConcept().addCoding(new Coding()
                .setSystem(OBSERVATION_CATEGORY_SYSTEM)
                .setCode(code)
                .setDisplay(display)));
    }

    private String toUcumCode(String unit) {
        if (!notBlank(unit)) return null;
        String u = unit.trim();
        return switch (u.toLowerCase(Locale.ROOT)) {
            case "mmhg" -> "mm[Hg]";
            case "ml/min/1.73m2", "ml/min/1.73m^2" -> "mL/min/{1.73_m2}";
            case "bpm", "/min" -> "/min";
            case "c", "°c" -> "Cel";
            case "f", "°f" -> "[degF]";
            default -> u;
        };
    }

    private void addEntry(Bundle bundle, String fullUrl, Resource resource) {
        bundle.addEntry()
                .setFullUrl(fullUrl)
                .setResource(resource);
    }

    private boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private boolean isIsoDate(String s) {
        return s.matches("^\\d{4}-\\d{2}-\\d{2}$");
    }

    private boolean isIsoDateOrDateTime(String s) {
        return s.matches("^\\d{4}-\\d{2}-\\d{2}(T\\d{2}:\\d{2}(:\\d{2})?.*)?$");
    }

    private BigDecimal tryParseDecimal(String s) {
        try {
            return new BigDecimal(s.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private String normalizeReferenceRange(String raw) {
        if (!notBlank(raw)) return null;
        return raw.trim()
                .replaceAll(">\\s+=", ">=")
                .replaceAll("<\\s+=", "<=")
                .replaceAll("\\s+", " ");
    }
}