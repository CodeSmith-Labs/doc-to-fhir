package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.ConditionItem;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.MedicationItem;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.ObservationItem;
import io.codesmith.doc_to_fhir.dto.ClinicalSanityReport;
import io.codesmith.doc_to_fhir.dto.ClinicalSanityReport.Finding;
import io.codesmith.doc_to_fhir.dto.ClinicalSanityReport.Severity;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Strict, document-type-aware deterministic clinical safety guardrails executed after merge
 * and before FHIR R4 triage.
 */
@Service
public class ClinicalSanityValidator {

    private static final Pattern ISO_DATE_PREFIX = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2})(?:$|T.*)");
    private static final Pattern ICD10_CM_PATTERN = Pattern.compile("^[A-TV-Z][0-9][0-9A-Z](?:\\.[0-9A-Z]{1,4})?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PLACEHOLDER_CODE = Pattern.compile("^(n/?a|none|null|unknown|pending|tbd|-+|\\.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern DOSE_VALUE_PATTERN = Pattern.compile("^\\s*(-?\\d+(?:\\.\\d+)?)\\b");

    private static final Set<String> VALID_CONDITION_STATUSES = Set.of(
            "active", "recurrence", "relapse", "inactive", "remission", "resolved"
    );

    private static final Set<String> VALID_MEDICATION_STATUSES = Set.of(
            "active", "completed", "stopped", "on-hold", "intended", "not-taken", "unknown"
    );

    private static final Set<String> NON_NEGATIVE_LAB_MARKERS = Set.of(
            "wbc", "rbc", "hemoglobin", "hgb", "hematocrit", "hct", "platelet", "plt", "mcv", "mch", "mchc",
            "neutrophil", "lymphocyte", "monocyte", "eosinophil", "basophil",
            "glucose", "creatinine", "egfr", "potassium", "sodium", "chloride", "bicarbonate", "co2",
            "calcium", "magnesium", "phosphorus", "albumin", "total protein",
            "ast", "alt", "alp", "alkaline phosphatase", "bilirubin",
            "inr", "pt", "ptt", "aptt", "d-dimer", "fibrinogen",
            "nt-probnp", "bnp", "troponin", "tsh", "free t4", "t4", "t3",
            "bun", "urea", "hba1c", "a1c", "cholesterol", "ldl", "hdl", "triglyceride",
            "ferritin", "iron", "tibc", "lactate", "crp", "esr", "procalcitonin", "lipase", "amylase"
    );

    private static final Set<String> NARRATIVE_EXAM_TERMS = Set.of(
            "general appearance", "appearance", "constitutional",
            "heent", "eyes", "ears", "nose", "throat", "neck", "thyroid",
            "cardiovascular", "cardiac exam", "heart exam", "pulmonary", "lungs", "respiratory exam",
            "chest exam", "abdomen", "abdominal", "gastrointestinal", "genitourinary",
            "musculoskeletal", "extremities", "peripheral vascular", "vascular",
            "skin", "dermatologic", "integumentary", "neurologic", "neurological",
            "psychiatric", "mental status", "lymphatic", "lymph nodes",
            "review of systems", "physical exam", "physical examination",
            "social history", "family history", "chief complaint",
            "disposition", "follow-up", "follow up", "assessment"
    );

    private static final Set<String> NARRATIVE_SHORT_TERMS = Set.of(
            "general", "head", "ent", "gi", "gu", "msk", "neuro", "psych", "ros", "hpi", "plan"
    );

    private static final Set<String> NARRATIVE_IMAGING_FINDINGS = Set.of(
            "cavity size", "chamber size", "wall motion", "regurgitation", "stenosis",
            "effusion", "pericardial", "valvular", "valve", "mitral", "tricuspid", "aortic", "pulmonic",
            "left ventricular", "right ventricular", "left atrial", "right atrial", "aorta", "ivc",
            "diastolic function", "systolic function", "filling pressure",
            "impression", "findings", "conclusion", "comparison", "technique", "indication",
            "consolidation", "infiltrate", "opacity", "opacities", "atelectasis", "pneumothorax",
            "cardiomegaly", "edema", "vascular congestion", "pleural", "mass", "nodule", "lesion",
            "fracture", "calcification", "thrombus", "embolism", "stenotic", "aneurysm"
    );

    private static final Set<String> NARRATIVE_PROCEDURE_ECG_FINDINGS = Set.of(
            "rhythm", "sinus", "axis", "st segment", "st-segment", "t wave", "t-wave",
            "p wave", "p-wave", "qrs", "pr interval narrative", "bundle branch", "rbbb", "lbbb",
            "hypertrophy", "ischemia", "ectopy", "ectopic", "fibrillation", "flutter", "bradycardia", "tachycardia",
            "gross description", "microscopic", "specimen", "margin", "margins", "histology",
            "biopsy", "cytology", "anesthesia", "estimated blood loss", "complications", "operative finding"
    );

    private static final Set<String> LAB_LIKE_DOC_TYPES = Set.of(
            "LAB_REPORT", "PATHOLOGY_REPORT", "MICROBIOLOGY_REPORT"
    );

    public ClinicalSanityReport validate(ClinicalExtractionResult result) {
        List<Finding> findings = new ArrayList<>();
        if (result == null) {
            findings.add(new Finding(Severity.REJECT, "EMPTY_RESULT", "Merged extraction result is null."));
            return new ClinicalSanityReport(findings);
        }

        String docType = isBlank(result.documentType()) ? "OTHER" : result.documentType().trim().toUpperCase(Locale.ROOT);
        LocalDate today = LocalDate.now();
        LocalDate dob = validatePatient(result, today, findings);
        LocalDate docDate = validateDocumentDate(result.documentDate(), today, dob, findings);

        validateDocumentCompleteness(result, docType, findings);
        validateBloodPressurePairs(result.observations(), findings);

        for (ObservationItem obs : result.observations()) {
            if (obs == null) continue;
            validateObservation(obs, docType, result.documentDate(), docDate, dob, today, findings);
        }

        for (ConditionItem cond : result.conditions()) {
            if (cond == null) continue;
            validateCondition(cond, dob, today, findings);
        }

        for (MedicationItem med : result.medications()) {
            if (med == null) continue;
            validateMedication(med, docType, findings);
        }

        return new ClinicalSanityReport(findings);
    }

    private LocalDate validatePatient(ClinicalExtractionResult result, LocalDate today, List<Finding> findings) {
        ClinicalExtractionResult.PatientInfo patient = result.patient();
        if (patient == null) {
            findings.add(new Finding(Severity.WARNING, "MISSING_MRN", "Patient MRN is missing."));
            findings.add(new Finding(Severity.WARNING, "MISSING_DOB", "Patient date of birth is missing."));
            return null;
        }
        if (isBlank(patient.mrn())) {
            findings.add(new Finding(Severity.WARNING, "MISSING_MRN", "Patient MRN is missing."));
        }
        if (isBlank(patient.dob())) {
            findings.add(new Finding(Severity.WARNING, "MISSING_DOB", "Patient date of birth is missing."));
            return null;
        }
        LocalDate dob = tryParseStrictIsoDate(patient.dob());
        if (dob == null) {
            findings.add(new Finding(Severity.WARNING, "INVALID_DOB_FORMAT",
                    "Patient date of birth is not a valid ISO date (YYYY-MM-DD)."));
            return null;
        }
        if (dob.isAfter(today)) {
            findings.add(new Finding(Severity.REJECT, "FUTURE_DOB",
                    "Patient birth date is in the future."));
        } else if (dob.isBefore(today.minusYears(130))) {
            findings.add(new Finding(Severity.REJECT, "IMPLAUSIBLE_DOB",
                    "Patient birth date is more than 130 years ago."));
        }
        return dob;
    }

    private LocalDate validateDocumentDate(String rawDocDate, LocalDate today, LocalDate dob, List<Finding> findings) {
        if (isBlank(rawDocDate)) {
            return null;
        }
        LocalDate docDate = tryParseStrictIsoDate(rawDocDate);
        if (docDate == null) {
            findings.add(new Finding(Severity.WARNING, "INVALID_DOCUMENT_DATE",
                    "Document date is not a valid ISO date (YYYY-MM-DD)."));
            return null;
        }
        if (docDate.isAfter(today.plusDays(1))) {
            findings.add(new Finding(Severity.WARNING, "FUTURE_DOCUMENT_DATE",
                    "Document date is in the future."));
        }
        if (dob != null && docDate.isBefore(dob)) {
            findings.add(new Finding(Severity.REJECT, "DOCUMENT_BEFORE_DOB",
                    "Document date precedes patient date of birth."));
        }
        return docDate;
    }

    private void validateDocumentCompleteness(ClinicalExtractionResult result, String docType, List<Finding> findings) {
        boolean completelyEmpty = result.observations().isEmpty()
                && result.conditions().isEmpty()
                && result.medications().isEmpty();
        if (completelyEmpty) {
            findings.add(new Finding(Severity.WARNING, "EMPTY_CLINICAL_CONTENT",
                    "Document (" + docType + ") yielded no observations, conditions, or medications."));
            return;
        }
        if (LAB_LIKE_DOC_TYPES.contains(docType) && result.observations().isEmpty()) {
            findings.add(new Finding(Severity.WARNING, "MISSING_LAB_OBSERVATIONS",
                    docType + " contains no extracted observations or results."));
        }
        if (("PRESCRIPTION".equals(docType) || "MEDICATION_LIST".equals(docType)) && result.medications().isEmpty()) {
            findings.add(new Finding(Severity.WARNING, "MISSING_MEDICATIONS",
                    docType + " contains no extracted medications."));
        }
        if ("DISCHARGE_SUMMARY".equals(docType) && result.conditions().isEmpty()) {
            findings.add(new Finding(Severity.WARNING, "MISSING_DISCHARGE_CONDITIONS",
                    "DISCHARGE_SUMMARY contains no extracted diagnoses or conditions."));
        }
    }

    private void validateBloodPressurePairs(List<ObservationItem> observations, List<Finding> findings) {
        Map<String, List<BigDecimal>> systolicByDate = new HashMap<>();
        Map<String, List<BigDecimal>> diastolicByDate = new HashMap<>();

        for (ObservationItem obs : observations) {
            if (obs == null || obs.testName() == null) continue;
            String name = obs.testName().toLowerCase(Locale.ROOT);
            BigDecimal val = tryParseDecimal(obs.valueAsText());
            if (val == null) continue;
            String dateKey = isBlank(obs.effectiveDate()) ? "" : obs.effectiveDate().trim();
            if (name.contains("blood pressure") && name.contains("systolic")) {
                if (val.doubleValue() < 40 || val.doubleValue() > 320) {
                    findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_BP_VALUE",
                            "Systolic BP (" + val + ") is outside physiologically possible bounds (40-320 mmHg)."));
                }
                systolicByDate.computeIfAbsent(dateKey, k -> new ArrayList<>()).add(val);
            } else if (name.contains("blood pressure") && name.contains("diastolic")) {
                if (val.doubleValue() < 20 || val.doubleValue() > 220) {
                    findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_BP_VALUE",
                            "Diastolic BP (" + val + ") is outside physiologically possible bounds (20-220 mmHg)."));
                }
                diastolicByDate.computeIfAbsent(dateKey, k -> new ArrayList<>()).add(val);
            }
        }

        for (Map.Entry<String, List<BigDecimal>> entry : systolicByDate.entrySet()) {
            List<BigDecimal> dias = diastolicByDate.getOrDefault(entry.getKey(), List.of());
            int pairs = Math.min(entry.getValue().size(), dias.size());
            for (int i = 0; i < pairs; i++) {
                BigDecimal sys = entry.getValue().get(i);
                BigDecimal dia = dias.get(i);
                if (sys.compareTo(dia) <= 0) {
                    findings.add(new Finding(Severity.REJECT, "INVALID_BP_PAIR",
                            "Systolic BP must be greater than diastolic BP."));
                }
            }
        }
    }

    private void validateObservation(ObservationItem obs,
                                     String docType,
                                     String rawDocumentDate,
                                     LocalDate docDate,
                                     LocalDate dob,
                                     LocalDate today,
                                     List<Finding> findings) {
        String displayName = isBlank(obs.testName()) ? "unnamed" : obs.testName().trim();
        String name = displayName.toLowerCase(Locale.ROOT);
        String valueText = obs.valueAsText();
        BigDecimal numeric = tryParseDecimal(valueText);

        if (isBlank(valueText)) {
            findings.add(new Finding(Severity.WARNING, "MISSING_OBSERVATION_VALUE",
                    "Observation '" + displayName + "' has an empty value."));
        }

        // Effective date validation
        if (isBlank(obs.effectiveDate())) {
            if (!isBlank(rawDocumentDate)) {
                findings.add(new Finding(Severity.WARNING, "FALLBACK_EFFECTIVE_DATE",
                        "Observation '" + displayName + "' missing its own effective_date; fell back to document_date."));
            }
        } else {
            LocalDate effDate = tryParseStrictIsoDate(obs.effectiveDate());
            if (effDate == null) {
                findings.add(new Finding(Severity.WARNING, "INVALID_EFFECTIVE_DATE",
                        "Observation '" + displayName + "' has invalid effective_date format."));
            } else {
                if (effDate.isAfter(today.plusDays(1))) {
                    findings.add(new Finding(Severity.WARNING, "FUTURE_EFFECTIVE_DATE",
                            "Observation '" + displayName + "' has a future effective_date."));
                }
                if (dob != null && effDate.isBefore(dob)) {
                    findings.add(new Finding(Severity.REJECT, "OBSERVATION_BEFORE_DOB",
                            "Observation '" + displayName + "' predates patient date of birth."));
                }
            }
        }

        // Validate printed_code is not a placeholder string
        if (!isBlank(obs.printedCode()) && PLACEHOLDER_CODE.matcher(obs.printedCode().trim()).matches()) {
            findings.add(new Finding(Severity.WARNING, "INVALID_PRINTED_CODE",
                    "Observation '" + displayName + "' contains a placeholder printed_code."));
        }

        // Strict terminology check: flag uncoded lab/quantitative/unit-bearing observations,
        // while allowing legitimate narrative exam, ROS, imaging/echo, ECG, and pathology findings.
        boolean hasUnit = !isBlank(obs.unit());
        boolean hasRefRange = !isBlank(obs.referenceRange());
        boolean isNarrativeFinding = isNarrativeClinicalFinding(name) && numeric == null && !hasUnit && !hasRefRange;

        if (isBlank(obs.printedCode())
                && !isKnownCanonicalObservation(name)
                && !isNarrativeFinding) {
            findings.add(new Finding(Severity.WARNING, "UNCODED_OBSERVATION",
                    "Observation '" + displayName + "' lacks a printed or canonical terminology code."));
        }

        if (numeric == null) {
            return;
        }

        double val = numeric.doubleValue();
        String unit = obs.unit() == null ? "" : obs.unit().trim().toLowerCase(Locale.ROOT);

        // Heart rate / pulse
        if (name.contains("heart rate") || name.equals("pulse") || name.contains("pulse rate")) {
            if (val < 20 || val > 300) {
                findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_HEART_RATE",
                        "Heart rate value is outside physiologically possible bounds (20-300 bpm)."));
            } else if (val < 35 || val > 220) {
                findings.add(new Finding(Severity.WARNING, "BORDERLINE_HEART_RATE",
                        "Heart rate value is extreme (outside 35-220 bpm); requires clinical review."));
            }
        }

        // Respiratory rate
        if (name.contains("respiratory rate") || name.equals("rr")) {
            if (val < 2 || val > 80) {
                findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_RESPIRATORY_RATE",
                        "Respiratory rate is outside physiologically possible bounds (2-80 /min)."));
            } else if (val < 6 || val > 50) {
                findings.add(new Finding(Severity.WARNING, "BORDERLINE_RESPIRATORY_RATE",
                        "Respiratory rate is extreme (outside 6-50 /min); requires clinical review."));
            }
        }

        // SpO2 plausibility
        if (name.contains("spo2") || name.contains("oxygen saturation")) {
            if (val < 0 || val > 100) {
                findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_SPO2",
                        "SpO2 value must be between 0% and 100%."));
            }
        }

        // Body temperature
        if (name.contains("temperature")) {
            if (unit.contains("f")) {
                if (val < 77 || val > 113) {
                    findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_TEMPERATURE",
                            "Temperature is outside physiologically possible range (77-113 F)."));
                }
            } else if (unit.contains("c") || unit.isEmpty()) {
                if (val < 25 || val > 45) {
                    findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_TEMPERATURE",
                            "Temperature is outside physiologically possible range (25-45 C)."));
                }
            }
        }

        // Weight / Height / BMI
        if (name.contains("weight") && !name.contains("molecular")) {
            if (unit.contains("lb") && (val < 0.6 || val > 1100)) {
                findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_WEIGHT",
                        "Body weight is outside plausible range (0.6-1100 lb)."));
            } else if ((unit.contains("kg") || unit.isEmpty()) && (val < 0.3 || val > 500)) {
                findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_WEIGHT",
                        "Body weight is outside plausible range (0.3-500 kg)."));
            }
        }
        if (name.contains("height") && !name.contains("fundal")) {
            if (unit.contains("in") && (val < 8 || val > 108)) {
                findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_HEIGHT",
                        "Body height is outside plausible range (8-108 in)."));
            } else if (unit.contains("cm") && (val < 20 || val > 275)) {
                findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_HEIGHT",
                        "Body height is outside plausible range (20-275 cm)."));
            }
        }
        if (name.equals("bmi") || name.contains("body mass index")) {
            if (val < 5 || val > 120) {
                findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_BMI",
                        "BMI is outside plausible range (5-120)."));
            }
        }

        // Cardiac metrics (LVEF / QTc)
        if (name.contains("lvef") || name.contains("ejection fraction")) {
            if (val < 1 || val > 95) {
                findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_LVEF",
                        "LVEF is outside plausible range (1-95%)."));
            }
        }
        if (name.contains("qtc") || (name.contains("qt interval") && name.contains("corrected"))) {
            if (val < 200 || val > 800) {
                findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_QTC",
                        "QTc interval is outside plausible range (200-800 ms)."));
            }
        }

        // eGFR unit and bounds
        if (name.contains("egfr")) {
            if (!isBlank(obs.unit())) {
                String unitNorm = unit.replace(" ", "");
                boolean validEgfrUnit = unitNorm.equals("ml/min/1.73m2")
                        || unitNorm.equals("ml/min/1.73m^2")
                        || unitNorm.equals("ml/min/{1.73_m2}");
                if (!validEgfrUnit) {
                    findings.add(new Finding(Severity.WARNING, "EGFR_UNIT_MISMATCH",
                            "eGFR unit does not match expected mL/min/{1.73_m2}."));
                }
            }
            if (val < 0 || val > 200) {
                findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_EGFR",
                        "eGFR value is outside plausible range (0-200 mL/min/{1.73_m2})."));
            }
        }

        // HbA1c / Potassium / Sodium / pH bounds
        if (name.contains("hba1c") || name.contains("hemoglobin a1c")) {
            if (val < 2 || val > 25) {
                findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_HBA1C",
                        "HbA1c is outside plausible range (2-25%)."));
            }
        }
        if (name.equals("potassium") || name.startsWith("potassium ") || name.contains("serum potassium")) {
            if (val < 0.5 || val > 12) {
                findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_POTASSIUM",
                        "Potassium is outside physiologically possible bounds (0.5-12 mmol/L)."));
            }
        }
        if (name.equals("sodium") || name.startsWith("sodium ") || name.contains("serum sodium")) {
            if (val < 80 || val > 200) {
                findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_SODIUM",
                        "Sodium is outside physiologically possible bounds (80-200 mmol/L)."));
            }
        }
        if (name.equals("ph") || name.endsWith(" ph")) {
            boolean urine = name.contains("urine");
            if (urine ? (val < 4.0 || val > 9.5) : (val < 6.5 || val > 8.0)) {
                findings.add(new Finding(Severity.REJECT, "IMPOSSIBLE_PH",
                        "Observation '" + displayName + "' pH value is outside plausible bounds."));
            }
        }

        // Non-negative lab check
        if (numeric.compareTo(BigDecimal.ZERO) < 0
                && NON_NEGATIVE_LAB_MARKERS.stream().anyMatch(name::contains)) {
            findings.add(new Finding(Severity.REJECT, "NEGATIVE_LAB_VALUE",
                    "Lab analyte '" + displayName + "' cannot be negative."));
        }
    }

    private void validateCondition(ConditionItem cond, LocalDate dob, LocalDate today, List<Finding> findings) {
        String displayName = isBlank(cond.name()) ? "unnamed" : cond.name().trim();
        if (isBlank(cond.name())) {
            findings.add(new Finding(Severity.WARNING, "MISSING_CONDITION_NAME",
                    "Condition entry is missing a name."));
        }
        if (!isBlank(cond.printedIcd10())) {
            String icd = cond.printedIcd10().trim();
            if (!ICD10_CM_PATTERN.matcher(icd).matches()) {
                findings.add(new Finding(Severity.WARNING, "INVALID_ICD10_FORMAT",
                        "Condition '" + displayName + "' has malformed ICD-10-CM code '" + icd + "'."));
            }
        }
        if (!isBlank(cond.clinicalStatus())) {
            String status = cond.clinicalStatus().trim().toLowerCase(Locale.ROOT);
            if (!VALID_CONDITION_STATUSES.contains(status)) {
                findings.add(new Finding(Severity.WARNING, "INVALID_CONDITION_STATUS",
                        "Condition '" + displayName + "' has unrecognized clinical_status '" + cond.clinicalStatus().trim() + "'."));
            }
        }
        if (!isBlank(cond.onsetDate())) {
            LocalDate onset = tryParseStrictIsoDate(cond.onsetDate());
            if (onset == null) {
                findings.add(new Finding(Severity.WARNING, "INVALID_ONSET_DATE",
                        "Condition '" + displayName + "' has invalid onset_date format."));
            } else {
                if (onset.isAfter(today.plusDays(1))) {
                    findings.add(new Finding(Severity.WARNING, "FUTURE_ONSET_DATE",
                            "Condition '" + displayName + "' has a future onset_date."));
                }
                if (dob != null && onset.isBefore(dob)) {
                    findings.add(new Finding(Severity.REJECT, "CONDITION_BEFORE_DOB",
                            "Condition '" + displayName + "' onset_date precedes patient date of birth."));
                }
            }
        }
    }

    private void validateMedication(MedicationItem med, String docType, List<Finding> findings) {
        String displayName = isBlank(med.name()) ? "unnamed" : med.name().trim();
        if (isBlank(med.name())) {
            findings.add(new Finding(Severity.WARNING, "MISSING_MEDICATION_NAME",
                    "Medication entry is missing a drug name."));
        }
        if (!isBlank(med.status())) {
            String status = med.status().trim().toLowerCase(Locale.ROOT);
            if (!VALID_MEDICATION_STATUSES.contains(status)) {
                findings.add(new Finding(Severity.WARNING, "INVALID_MEDICATION_STATUS",
                        "Medication '" + displayName + "' has unrecognized status '" + med.status().trim() + "'."));
            }
        }
        if (!isBlank(med.dose())) {
            Matcher m = DOSE_VALUE_PATTERN.matcher(med.dose());
            if (m.find()) {
                BigDecimal doseVal = tryParseDecimal(m.group(1));
                if (doseVal != null && doseVal.compareTo(BigDecimal.ZERO) < 0) {
                    findings.add(new Finding(Severity.REJECT, "NEGATIVE_MEDICATION_DOSE",
                            "Medication '" + displayName + "' has a negative dose."));
                }
            }
        } else if (("PRESCRIPTION".equals(docType) || "MEDICATION_LIST".equals(docType))
                && "active".equalsIgnoreCase(med.status() == null ? "" : med.status().trim())) {
            findings.add(new Finding(Severity.WARNING, "MISSING_MEDICATION_DOSE",
                    "Active medication '" + displayName + "' in " + docType + " is missing a dose."));
        }
    }

    private boolean isKnownCanonicalObservation(String n) {
        return n.contains("blood pressure") || n.contains("heart rate") || n.equals("pulse")
                || n.contains("respiratory rate") || n.contains("spo2") || n.contains("oxygen saturation")
                || n.contains("temperature") || n.contains("weight") || n.contains("height")
                || n.contains("bmi") || n.contains("lvef") || n.contains("ejection fraction")
                || n.contains("qtc") || n.contains("qt interval") || n.contains("blood culture")
                || n.contains("echocardiogram") || n.contains("tte") || n.contains("tee")
                || n.contains("radiograph") || n.contains("x-ray") || n.contains("xray") || n.contains("cxr")
                || n.contains("electrocardiogram") || n.contains("ecg") || n.contains("ekg")
                || n.contains("leukocyte esterase") || n.contains("nitrite")
                || n.contains("urine") || n.contains("urinalysis");
    }

    private boolean isNarrativeClinicalFinding(String n) {
        for (String term : NARRATIVE_SHORT_TERMS) {
            if (n.equals(term) || Pattern.compile("\\b" + Pattern.quote(term) + "\\b").matcher(n).find()) {
                return true;
            }
        }
        for (String term : NARRATIVE_EXAM_TERMS) {
            if (n.equals(term) || n.contains(term)) {
                return true;
            }
        }
        for (String term : NARRATIVE_IMAGING_FINDINGS) {
            if (n.contains(term)) {
                return true;
            }
        }
        for (String term : NARRATIVE_PROCEDURE_ECG_FINDINGS) {
            if (n.contains(term)) {
                return true;
            }
        }
        return false;
    }

    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private BigDecimal tryParseDecimal(String s) {
        if (isBlank(s)) return null;
        try {
            return new BigDecimal(s.replace("%", "").trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private LocalDate tryParseStrictIsoDate(String s) {
        if (isBlank(s)) return null;
        Matcher m = ISO_DATE_PREFIX.matcher(s.trim());
        if (!m.matches()) {
            return null;
        }
        try {
            return LocalDate.parse(m.group(1));
        } catch (DateTimeParseException ex) {
            return null;
        }
    }
}
