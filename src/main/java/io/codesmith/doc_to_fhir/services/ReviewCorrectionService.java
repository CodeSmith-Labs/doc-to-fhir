package io.codesmith.doc_to_fhir.services;

import ca.uhn.fhir.context.FhirContext;
import io.codesmith.doc_to_fhir.dto.ReviewCorrections;
import io.codesmith.doc_to_fhir.dto.ReviewCorrections.ObservationFix;
import io.codesmith.doc_to_fhir.dto.ValidationReport;
import lombok.RequiredArgsConstructor;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.CodeableConcept;
import org.hl7.fhir.r4.model.Coding;
import org.hl7.fhir.r4.model.DateTimeType;
import org.hl7.fhir.r4.model.DateType;
import org.hl7.fhir.r4.model.Identifier;
import org.hl7.fhir.r4.model.Narrative;
import org.hl7.fhir.r4.model.Observation;
import org.hl7.fhir.r4.model.Patient;
import org.hl7.fhir.r4.model.Provenance;
import org.hl7.fhir.r4.model.Quantity;
import org.hl7.fhir.r4.model.Reference;
import org.hl7.fhir.r4.model.StringType;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Applies human-verified corrections to a FHIR R4 Bundle, re-validates it, and updates
 * Provenance without exposing raw PHI in audit logs.
 */
@Service
@RequiredArgsConstructor
public class ReviewCorrectionService {

    private static final String MRN_BASE = "https://vaultintake.codesmith.io/";
    private static final String LOINC_SYSTEM = "http://loinc.org";

    private final FhirContext fhirContext;
    private final FhirValidationService fhirValidationService;

    public CorrectionOutcome applyCorrections(String bundleJson,
                                              String tenantId,
                                              String reviewer,
                                              ReviewCorrections corrections,
                                              List<String> existingIssues) {
        if (bundleJson == null || bundleJson.isBlank()) {
            throw new IllegalArgumentException("No extracted record is available to update.");
        }

        Bundle bundle = fhirContext.newJsonParser().parseResource(Bundle.class, bundleJson);
        List<String> updatedFields = new ArrayList<>();
        List<FieldChange> changes = new ArrayList<>();
        Set<String> fixedObsDates = new HashSet<>();
        Set<String> fixedObsCodes = new HashSet<>();
        boolean mrnSet = false;
        boolean dobSet = false;

        Patient patient = bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(Patient.class::isInstance)
                .map(Patient.class::cast)
                .findFirst()
                .orElse(null);

        if (corrections != null) {
            if (notBlank(corrections.patientMrn())) {
                if (patient == null) {
                    throw new IllegalArgumentException("No patient record found to update MRN.");
                }
                String mrnSystem = MRN_BASE + tenantId + "/mrn";
                Identifier existingMrn = patient.getIdentifier().stream()
                        .filter(i -> mrnSystem.equals(i.getSystem()))
                        .findFirst()
                        .orElse(null);
                String newMrn = corrections.patientMrn().trim();
                String oldMrn = existingMrn != null && existingMrn.hasValue() ? existingMrn.getValue() : null;
                if (existingMrn != null) {
                    existingMrn.setValue(newMrn);
                } else {
                    patient.addIdentifier()
                            .setSystem(mrnSystem)
                            .setValue(newMrn);
                }
                refreshPatientNarrative(patient);
                updatedFields.add("patient.mrn");
                changes.add(new FieldChange("patient.mrn", "Patient", oldMrn, newMrn));
                mrnSet = true;
            }

            if (notBlank(corrections.patientDob())) {
                if (patient == null) {
                    throw new IllegalArgumentException("No patient record found to update date of birth.");
                }
                LocalDate dob = parseStrictDate(corrections.patientDob(), "Date of birth");
                LocalDate today = LocalDate.now();
                if (dob.isAfter(today)) {
                    throw new IllegalArgumentException("Date of birth cannot be in the future.");
                }
                if (dob.isBefore(today.minusYears(130))) {
                    throw new IllegalArgumentException("Date of birth must be within the last 130 years.");
                }
                String oldDob = patient.hasBirthDateElement() ? patient.getBirthDateElement().getValueAsString() : null;
                String newDob = dob.toString();
                patient.setBirthDateElement(new DateType(newDob));
                refreshPatientNarrative(patient);
                updatedFields.add("patient.dob");
                changes.add(new FieldChange("patient.dob", "Patient", oldDob, newDob));
                dobSet = true;
            }

            if (corrections.observations() != null) {
                for (ObservationFix fix : corrections.observations()) {
                    if (fix == null || !fix.hasAny()) continue;
                    Observation obs = findObservation(bundle, fix);
                    if (obs == null) continue;
                    String obsName = obs.getCode().hasText() ? obs.getCode().getText().trim() : "observation";

                    if (notBlank(fix.effectiveDate())) {
                        LocalDate effDate = parseStrictDate(fix.effectiveDate(), "Test date for '" + obsName + "'");
                        if (effDate.isAfter(LocalDate.now().plusDays(1))) {
                            throw new IllegalArgumentException("Test date for '" + obsName + "' cannot be in the future.");
                        }
                        String oldDate = obs.hasEffectiveDateTimeType()
                                ? obs.getEffectiveDateTimeType().getValueAsString() : null;
                        boolean wasFallback = obs.getNote().stream()
                                .anyMatch(n -> n.hasText() && n.getText().contains("defaulted to document_date"));
                        String beforeDate = oldDate == null ? null : (wasFallback ? oldDate + " (fallback)" : oldDate);
                        String newDate = effDate.toString();
                        obs.setEffective(new DateTimeType(newDate));
                        obs.getNote().removeIf(n -> n.hasText() && n.getText().contains("defaulted to document_date"));
                        fixedObsDates.add(obsName.toLowerCase(Locale.ROOT));
                        updatedFields.add("observation.date");
                        changes.add(new FieldChange("observation.date", obsName, beforeDate, newDate));
                    }

                    if (notBlank(fix.code())) {
                        String code = fix.code().trim();
                        String oldCode = obs.getCode().getCoding().stream()
                                .filter(c -> c != null && LOINC_SYSTEM.equals(c.getSystem()))
                                .map(c -> c.getCode())
                                .findFirst()
                                .orElse(null);
                        boolean alreadyCoded = oldCode != null;
                        if (!alreadyCoded) {
                            obs.getCode().addCoding(new Coding()
                                    .setSystem(LOINC_SYSTEM)
                                    .setCode(code)
                                    .setDisplay(obsName));
                        } else {
                            obs.getCode().getCoding().stream()
                                    .filter(c -> LOINC_SYSTEM.equals(c.getSystem()))
                                    .findFirst()
                                    .ifPresent(c -> c.setCode(code));
                        }
                        fixedObsCodes.add(obsName.toLowerCase(Locale.ROOT));
                        updatedFields.add("observation.code");
                        changes.add(new FieldChange("observation.code", obsName, oldCode, code));
                    }

                    if (notBlank(fix.value())) {
                        String val = fix.value().trim();
                        String oldVal = null;
                        if (obs.getValue() instanceof Quantity qty) {
                            oldVal = qty.hasValue() ? qty.getValue().toPlainString() : null;
                            BigDecimal num;
                            try {
                                num = new BigDecimal(val);
                            } catch (NumberFormatException ex) {
                                throw new IllegalArgumentException(
                                        "Value for '" + obsName + "' must be a number.");
                            }
                            qty.setValue(num);
                        } else {
                            if (obs.getValue() instanceof StringType st && st.hasValue()) {
                                oldVal = st.getValue();
                            }
                            obs.setValue(new StringType(val));
                        }
                        updatedFields.add("observation.value");
                        changes.add(new FieldChange("observation.value", obsName, oldVal, val));
                    }

                    refreshObservationNarrative(obs);
                }
            }
        }

        // Record human reviewer as verifier agent on Provenance
        bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(Provenance.class::isInstance)
                .map(Provenance.class::cast)
                .findFirst()
                .ifPresent(prov -> prov.addAgent()
                        .setType(new CodeableConcept().addCoding(new Coding()
                                .setSystem("http://terminology.hl7.org/CodeSystem/provenance-participant-type")
                                .setCode("verifier")
                                .setDisplay("Verifier")))
                        .setWho(new Reference().setDisplay(reviewer)));

        ValidationReport fhirReport = fhirValidationService.validate(bundle);
        if (!fhirReport.valid()) {
            throw new IllegalArgumentException(
                    "Corrections could not be saved because the updated record failed validation: "
                            + String.join("; ", fhirReport.issues()));
        }

        // Filter out warnings resolved by human corrections while preserving unresolved ones
        List<String> remainingIssues = new ArrayList<>();
        if (existingIssues != null) {
            for (String issue : existingIssues) {
                if (mrnSet && issue.contains("MISSING_MRN")) continue;
                if (dobSet && (issue.contains("MISSING_DOB") || issue.contains("INVALID_DOB_FORMAT"))) continue;
                if (matchesFixedObservation(issue, "FALLBACK_EFFECTIVE_DATE", fixedObsDates)) continue;
                if (matchesFixedObservation(issue, "UNCODED_OBSERVATION", fixedObsCodes)) continue;
                if (issue.startsWith("[ERROR]") || issue.startsWith("[FATAL]")) continue;
                remainingIssues.add(issue);
            }
        }

        String updatedJson = fhirContext.newJsonParser().setPrettyPrint(true).encodeResourceToString(bundle);
        return new CorrectionOutcome(updatedJson, remainingIssues, fhirReport.valid(), updatedFields, changes);
    }

    private boolean matchesFixedObservation(String issue, String ruleCode, Set<String> fixedNamesLower) {
        if (fixedNamesLower.isEmpty() || !issue.contains(ruleCode)) {
            return false;
        }
        String lower = issue.toLowerCase(Locale.ROOT);
        for (String name : fixedNamesLower) {
            if (lower.contains("'" + name + "'")) {
                return true;
            }
        }
        return false;
    }

    private Observation findObservation(Bundle bundle, ObservationFix fix) {
        List<Observation> all = bundle.getEntry().stream()
                .map(e -> e.getResource())
                .filter(Observation.class::isInstance)
                .map(Observation.class::cast)
                .toList();

        if (notBlank(fix.observationId())) {
            String targetId = fix.observationId().trim();
            for (Observation o : all) {
                if (targetId.equals(o.getIdElement().getIdPart()) || targetId.equals(o.getId())) {
                    return o;
                }
            }
        }
        if (notBlank(fix.testName())) {
            String targetName = fix.testName().trim().toLowerCase(Locale.ROOT);
            for (Observation o : all) {
                String name = o.getCode().hasText() ? o.getCode().getText().trim().toLowerCase(Locale.ROOT) : "";
                if (targetName.equals(name)) {
                    return o;
                }
            }
        }
        return null;
    }

    private void refreshPatientNarrative(Patient patient) {
        String name = patient.hasName() && patient.getNameFirstRep().hasText()
                ? patient.getNameFirstRep().getText() : "Patient";
        StringBuilder sb = new StringBuilder("Patient: ").append(name);
        if (patient.hasGender()) sb.append(", ").append(patient.getGender().toCode());
        if (patient.hasBirthDateElement()) sb.append(", DOB ").append(patient.getBirthDateElement().getValueAsString());
        if (patient.hasIdentifier() && patient.getIdentifierFirstRep().hasValue()) {
            sb.append(", MRN ").append(patient.getIdentifierFirstRep().getValue());
        }
        setNarrative(patient, sb.toString());
    }

    private void refreshObservationNarrative(Observation obs) {
        String label = obs.getCode().hasText() ? obs.getCode().getText() : "Observation";
        StringBuilder sb = new StringBuilder(label);
        if (obs.getValue() instanceof Quantity qty && qty.hasValue()) {
            sb.append(": ").append(qty.getValue().toPlainString());
            if (qty.hasUnit()) sb.append(" ").append(qty.getUnit());
        } else if (obs.getValue() instanceof StringType st && st.hasValue()) {
            sb.append(": ").append(st.getValue());
        }
        if (obs.hasEffectiveDateTimeType()) {
            sb.append(" on ").append(obs.getEffectiveDateTimeType().getValueAsString());
        }
        setNarrative(obs, sb.toString());
    }

    private void setNarrative(org.hl7.fhir.r4.model.DomainResource resource, String summary) {
        String escaped = summary.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
        Narrative narrative = new Narrative();
        narrative.setStatus(Narrative.NarrativeStatus.GENERATED);
        narrative.setDivAsString("<div xmlns=\"http://www.w3.org/1999/xhtml\"><p>" + escaped + "</p></div>");
        resource.setText(narrative);
    }

    private LocalDate parseStrictDate(String raw, String fieldLabel) {
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException ex) {
            throw new IllegalArgumentException(fieldLabel + " must be a valid date (YYYY-MM-DD).");
        }
    }

    private boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    public record FieldChange(
            String field,
            String target,
            String before,
            String after
    ) {}

    public record CorrectionOutcome(
            String updatedBundleJson,
            List<String> remainingIssues,
            boolean valid,
            List<String> updatedFields,
            List<FieldChange> changes
    ) {}
}
