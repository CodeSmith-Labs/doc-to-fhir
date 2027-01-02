package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import io.codesmith.doc_to_fhir.dto.ExtractionProvenance;
import org.hl7.fhir.r4.model.*;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
    private static final String RXNORM_SYSTEM = "http://www.nlm.nih.gov/research/umls/rxnorm";
    private static final String NPI_SYSTEM = "http://hl7.org/fhir/sid/us-npi";
    private static final String IDENTIFIER_BASE = "https://vaultintake.codesmith.io/";
    private static final String LOCAL_CODE_SYSTEM = "https://vaultintake.codesmith.io/local-code";
    private static final String PROVENANCE_EXT_PROMPT_VERSION = "https://vaultintake.codesmith.io/fhir/StructureDefinition/prompt-version";
    private static final String PROVENANCE_EXT_PAGE_NUMBERS = "https://vaultintake.codesmith.io/fhir/StructureDefinition/source-pages";
    private static final Pattern LOINC_PATTERN = Pattern.compile("^\\d{1,7}-\\d$");
    private static final Pattern SIMPLE_DOSE_PATTERN = Pattern.compile("^(\\d+(?:\\.\\d+)?)\\s+([A-Za-zµ%/%]+)$");
    private static final Pattern PERCENT_VALUE_PATTERN = Pattern.compile("^(\\d+(?:\\.\\d+)?)\\s*%$");
    private static final Pattern FOR_DURATION_PATTERN = Pattern.compile("\\bfor\\s+(\\d+(?:\\.\\d+)?)\\s+(day|days|week|weeks|month|months)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern PAREN_NOTE_PATTERN = Pattern.compile("\\(([^)]+)\\)");
    private static final Set<String> VALID_CONDITION_CLINICAL_STATUSES = Set.of(
            "active", "recurrence", "relapse", "inactive", "remission", "resolved"
    );
    private static final Map<String, RxNormMapping> RXNORM_BY_DRUG = Map.ofEntries(
            Map.entry("furosemide", new RxNormMapping("4603", "furosemide")),
            Map.entry("carvedilol", new RxNormMapping("20352", "carvedilol")),
            Map.entry("lisinopril", new RxNormMapping("29046", "lisinopril")),
            Map.entry("empagliflozin", new RxNormMapping("1545653", "empagliflozin")),
            Map.entry("azithromycin", new RxNormMapping("18631", "azithromycin")),
            Map.entry("atorvastatin", new RxNormMapping("83367", "atorvastatin")),
            Map.entry("metformin", new RxNormMapping("6809", "metformin")),
            Map.entry("potassium chloride", new RxNormMapping("8591", "potassium chloride")),
            Map.entry("aspirin", new RxNormMapping("1191", "aspirin")),
            Map.entry("clopidogrel", new RxNormMapping("32968", "clopidogrel")),
            Map.entry("apixaban", new RxNormMapping("1364430", "apixaban")),
            Map.entry("spironolactone", new RxNormMapping("9997", "spironolactone"))
    );

    /**
     * Maps a merged ClinicalExtractionResult into an HL7 FHIR R4 Collection Bundle.
     */
    public Bundle toFhirBundle(ClinicalExtractionResult result) {
        return toFhirBundle(result, null);
    }

    /**
     * Maps a merged ClinicalExtractionResult into an HL7 FHIR R4 Collection Bundle,
     * optionally attaching a Provenance resource linking every entry back to the source document.
     */
    public Bundle toFhirBundle(ClinicalExtractionResult result, ExtractionProvenance provenance) {
        Bundle bundle = new Bundle();
        bundle.setId(UUID.randomUUID().toString());
        bundle.setType(Bundle.BundleType.COLLECTION);

        String tenantId = (provenance != null && notBlank(provenance.tenantId()))
                ? provenance.tenantId().trim()
                : "default";

        // 1. Patient
        Patient patient = mapPatient(result.patient(), tenantId);
        String patientFullUrl = "urn:uuid:" + patient.getId();
        addEntry(bundle, patientFullUrl, patient);

        // 2. Practitioner / Organization / Provider (optional)
        Reference providerRef = null;
        if (result.provider() != null) {
            Reference organizationRef = null;
            if (notBlank(result.provider().facility())) {
                Organization org = mapOrganization(result.provider().facility());
                String orgFullUrl = "urn:uuid:" + org.getId();
                addEntry(bundle, orgFullUrl, org);
                organizationRef = new Reference(orgFullUrl).setDisplay(result.provider().facility().trim());
            }

            if (notBlank(result.provider().name())) {
                Practitioner practitioner = mapPractitioner(result.provider());
                String practitionerFullUrl = "urn:uuid:" + practitioner.getId();
                addEntry(bundle, practitionerFullUrl, practitioner);
                providerRef = new Reference(practitionerFullUrl).setDisplay(result.provider().name().trim());

                if (organizationRef != null) {
                    PractitionerRole role = new PractitionerRole();
                    role.setId(UUID.randomUUID().toString());
                    role.setPractitioner(providerRef);
                    role.setOrganization(organizationRef);
                    setNarrative(role, "%s at %s".formatted(result.provider().name().trim(), result.provider().facility().trim()));
                    addEntry(bundle, "urn:uuid:" + role.getId(), role);
                }
            } else if (organizationRef != null) {
                providerRef = organizationRef;
            }
        }

        Reference patientRef = new Reference(patientFullUrl);
        if (result.patient() != null && notBlank(result.patient().fullName())) {
            patientRef.setDisplay(result.patient().fullName().trim());
        }

        // 3. Observations (group BP systolic + diastolic per effective date into US Core panels)
        Map<String, BpGroup> bpGroups = new LinkedHashMap<>();

        for (ClinicalExtractionResult.ObservationItem item : result.observations()) {
            String name = item.testName() == null ? "" : item.testName().toLowerCase(Locale.ROOT);
            if (name.contains("blood pressure") && name.contains("systolic")) {
                bpGroups.computeIfAbsent(bpGroupKey(item.effectiveDate()), k -> new BpGroup())
                        .systolic.addLast(item);
            } else if (name.contains("blood pressure") && name.contains("diastolic")) {
                bpGroups.computeIfAbsent(bpGroupKey(item.effectiveDate()), k -> new BpGroup())
                        .diastolic.addLast(item);
            } else {
                Observation obs = mapObservation(item, result.documentDate(), patientRef, providerRef);
                addEntry(bundle, "urn:uuid:" + obs.getId(), obs);
            }
        }

        for (BpGroup group : bpGroups.values()) {
            while (!group.systolic.isEmpty() || !group.diastolic.isEmpty()) {
                ClinicalExtractionResult.ObservationItem systolic = group.systolic.pollFirst();
                ClinicalExtractionResult.ObservationItem diastolic = group.diastolic.pollFirst();
                Observation bpPanel = mapBloodPressurePanel(
                        systolic, diastolic, result.documentDate(), patientRef, providerRef);
                addEntry(bundle, "urn:uuid:" + bpPanel.getId(), bpPanel);
            }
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

        // 6. Provenance (source document hash, model name, extraction timestamp)
        if (provenance != null) {
            Provenance prov = mapProvenance(bundle, provenance);
            addEntry(bundle, "urn:uuid:" + prov.getId(), prov);
        }

        return bundle;
    }

    private Patient mapPatient(ClinicalExtractionResult.PatientInfo info, String tenantId) {
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID().toString());

        if (info == null) {
            setNarrative(patient, "Patient (no demographics extracted)");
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
            patient.setBirthDateElement(new DateType(info.dob().trim()));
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
                    .setSystem(IDENTIFIER_BASE + tenantId + "/mrn")
                    .setValue(info.mrn());
        }

        StringBuilder summary = new StringBuilder("Patient");
        if (notBlank(info.fullName())) summary.append(": ").append(info.fullName().trim());
        if (notBlank(info.gender())) summary.append(", ").append(info.gender().trim());
        if (notBlank(info.dob())) summary.append(", DOB ").append(info.dob().trim());
        if (notBlank(info.mrn())) summary.append(", MRN ").append(info.mrn().trim());
        setNarrative(patient, summary.toString());

        return patient;
    }

    private Practitioner mapPractitioner(ClinicalExtractionResult.ProviderInfo info) {
        Practitioner practitioner = new Practitioner();
        practitioner.setId(UUID.randomUUID().toString());
        practitioner.addName().setText(info.name().trim());

        if (notBlank(info.npi())) {
            practitioner.addIdentifier()
                    .setSystem(NPI_SYSTEM)
                    .setValue(info.npi().trim());
        }

        String summary = notBlank(info.npi())
                ? "Practitioner: %s (NPI %s)".formatted(info.name().trim(), info.npi().trim())
                : "Practitioner: %s".formatted(info.name().trim());
        setNarrative(practitioner, summary);

        return practitioner;
    }

    private Organization mapOrganization(String facility) {
        Organization org = new Organization();
        org.setId(UUID.randomUUID().toString());
        org.setName(facility.trim());
        setNarrative(org, "Organization: " + facility.trim());
        return org;
    }

    private Observation mapObservation(
            ClinicalExtractionResult.ObservationItem item,
            String documentDate,
            Reference patientRef,
            Reference providerRef) {

        Observation obs = new Observation();
        obs.setId(UUID.randomUUID().toString());
        obs.setStatus(Observation.ObservationStatus.FINAL);
        applyCategory(obs, classifyCategory(item));
        obs.setSubject(patientRef);

        if (providerRef != null) {
            obs.addPerformer(providerRef);
        }

        // Code: use explicitly printed code (LOINC if valid syntax, else local), or well-known vital/UA/cardiac/culture LOINC
        CodeableConcept code = new CodeableConcept().setText(item.testName());
        if (notBlank(item.printedCode())) {
            String printed = item.printedCode().trim();
            String system = LOINC_PATTERN.matcher(printed).matches() ? LOINC_SYSTEM : LOCAL_CODE_SYSTEM;
            code.addCoding()
                    .setSystem(system)
                    .setCode(printed)
                    .setDisplay(item.testName());
        } else {
            LoincMapping canonical = lookupCanonicalLoinc(item.testName());
            if (canonical != null) {
                code.setText(canonical.display());
                code.addCoding()
                        .setSystem(LOINC_SYSTEM)
                        .setCode(canonical.code())
                        .setDisplay(canonical.display());
            }
        }
        obs.setCode(code);

        // Value: numeric Quantity (with UCUM only for verified units), LVEF/percent strings, vs qualitative StringType
        String rawValue = item.valueAsText();
        if (notBlank(rawValue)) {
            BigDecimal numeric = tryParseDecimal(rawValue);
            if (numeric != null) {
                obs.setValue(buildQuantity(numeric, item.unit()));
            } else {
                Matcher pctMatcher = PERCENT_VALUE_PATTERN.matcher(rawValue.trim());
                if (isLvefTest(item.testName()) && pctMatcher.matches()) {
                    BigDecimal pct = tryParseDecimal(pctMatcher.group(1));
                    obs.setValue(pct != null ? buildQuantity(pct, "%") : new StringType(rawValue.trim()));
                } else {
                    obs.setValue(new StringType(rawValue.trim()));
                }
            }
        }

        // Reference range
        if (notBlank(item.referenceRange())) {
            obs.addReferenceRange().setText(normalizeReferenceRange(item.referenceRange()));
        }

        // Interpretation flag (H, L, N, A, HH, LL) — clinical safety guard drops false "N" on reduced LVEF (<50%)
        String interp = notBlank(item.interpretation())
                ? item.interpretation().trim().toUpperCase(Locale.ROOT)
                : null;
        if ("N".equals(interp) && isReducedLvef(item)) {
            interp = null;
        }
        if (interp != null) {
            obs.addInterpretation(new CodeableConcept()
                    .addCoding(new Coding()
                            .setSystem(INTERPRETATION_SYSTEM)
                            .setCode(interp)));
        }

        // Effective date with deterministic fallback to document_date + provenance note
        String effectiveDate = notBlank(item.effectiveDate()) ? item.effectiveDate().trim() : (notBlank(documentDate) ? documentDate.trim() : null);
        if (effectiveDate != null && isIsoDateOrDateTime(effectiveDate)) {
            obs.setEffective(new DateTimeType(effectiveDate));
            if (!notBlank(item.effectiveDate())) {
                obs.addNote(new Annotation()
                        .setText("effectiveDateTime defaulted to document_date (" + effectiveDate + ")"));
            }
        }

        StringBuilder obsSummary = new StringBuilder();
        obsSummary.append(notBlank(item.testName()) ? item.testName().trim() : "Observation");
        if (notBlank(rawValue)) {
            obsSummary.append(": ").append(rawValue.trim());
            if (notBlank(item.unit())) {
                obsSummary.append(" ").append(item.unit().trim());
            }
        }
        if (interp != null) {
            obsSummary.append(" (").append(interp).append(")");
        }
        if (effectiveDate != null) {
            obsSummary.append(" on ").append(effectiveDate);
        }
        setNarrative(obs, obsSummary.toString());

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
        applyCategory(bp, ObservationCategory.VITAL_SIGNS);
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

        String effectiveDate = itemDate != null && !itemDate.isBlank()
                ? itemDate.trim()
                : (documentDate != null && !documentDate.isBlank() ? documentDate.trim() : null);
        if (effectiveDate != null && isIsoDateOrDateTime(effectiveDate)) {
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

        String sysText = systolic != null && notBlank(systolic.valueAsText()) ? systolic.valueAsText().trim() : "—";
        String diaText = diastolic != null && notBlank(diastolic.valueAsText()) ? diastolic.valueAsText().trim() : "—";
        String bpSummary = "Blood pressure: %s/%s mmHg".formatted(sysText, diaText)
                + (effectiveDate != null ? " on " + effectiveDate : "");
        setNarrative(bp, bpSummary);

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

        String rawValue = item.valueAsText();
        if (notBlank(rawValue)) {
            BigDecimal numeric = tryParseDecimal(rawValue);
            if (numeric != null) {
                String unit = notBlank(item.unit()) ? item.unit().trim() : "mmHg";
                comp.setValue(buildQuantity(numeric, unit));
            } else {
                comp.setValue(new StringType(rawValue.trim()));
            }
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
        } else {
            Icd10Mapping canonicalIcd = lookupCanonicalIcd10(item.name());
            if (canonicalIcd != null) {
                code.addCoding()
                        .setSystem(ICD10_SYSTEM)
                        .setCode(canonicalIcd.code())
                        .setDisplay(canonicalIcd.display());
            }
        }
        cond.setCode(code);

        if (notBlank(item.clinicalStatus())) {
            String status = item.clinicalStatus().trim().toLowerCase(Locale.ROOT);
            if (VALID_CONDITION_CLINICAL_STATUSES.contains(status)) {
                cond.setClinicalStatus(new CodeableConcept()
                        .addCoding(new Coding()
                                .setSystem(CONDITION_CLINICAL_SYSTEM)
                                .setCode(status)));
            }
        }

        if (notBlank(item.onsetDate()) && isIsoDateOrDateTime(item.onsetDate())) {
            cond.setOnset(new DateTimeType(item.onsetDate().trim()));
        }

        StringBuilder condSummary = new StringBuilder("Condition: ");
        condSummary.append(notBlank(item.name()) ? item.name().trim() : "Unspecified");
        if (notBlank(item.printedIcd10())) {
            condSummary.append(" (").append(item.printedIcd10().trim()).append(")");
        }
        if (cond.hasClinicalStatus()) {
            condSummary.append(" — ").append(cond.getClinicalStatus().getCodingFirstRep().getCode());
        }
        setNarrative(cond, condSummary.toString());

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

        CodeableConcept medCode = new CodeableConcept().setText(item.name());
        RxNormMapping rxnorm = lookupRxNorm(item.name());
        if (rxnorm != null) {
            medCode.addCoding()
                    .setSystem(RXNORM_SYSTEM)
                    .setCode(rxnorm.rxcui())
                    .setDisplay(rxnorm.display());
        }
        med.setMedication(medCode);

        StringBuilder sig = new StringBuilder();
        if (notBlank(item.dose())) sig.append(item.dose()).append(" ");
        if (notBlank(item.route())) sig.append(item.route()).append(" ");
        if (notBlank(item.frequency())) sig.append(item.frequency());

        if (!sig.isEmpty()) {
            Dosage dosage = med.addDosage().setText(sig.toString().trim());
            if (notBlank(item.route())) {
                dosage.setRoute(new CodeableConcept().setText(item.route().trim()));
            }
            if (notBlank(item.frequency())) {
                applyStructuredTiming(med, dosage, item.frequency().trim());
            }
            if (notBlank(item.dose())) {
                Matcher doseMatcher = SIMPLE_DOSE_PATTERN.matcher(item.dose().trim());
                if (doseMatcher.matches()) {
                    BigDecimal value = tryParseDecimal(doseMatcher.group(1));
                    if (value != null) {
                        dosage.addDoseAndRate().setDose(buildQuantity(value, doseMatcher.group(2)));
                    }
                }
            }
        }

        StringBuilder medSummary = new StringBuilder("Medication: ");
        medSummary.append(notBlank(item.name()) ? item.name().trim() : "Unspecified");
        if (!sig.isEmpty()) {
            medSummary.append(" — ").append(sig.toString().trim());
        }
        medSummary.append(" (").append(med.getStatus().toCode()).append(")");
        setNarrative(med, medSummary.toString());

        return med;
    }

    private Provenance mapProvenance(Bundle bundle, ExtractionProvenance provenance) {
        Provenance prov = new Provenance();
        prov.setId(UUID.randomUUID().toString());
        prov.setRecorded(Date.from(provenance.extractedAt()));
        prov.setActivity(new CodeableConcept().addCoding(new Coding()
                .setSystem("http://terminology.hl7.org/CodeSystem/v3-DataOperation")
                .setCode("CREATE")
                .setDisplay("create")));

        for (Bundle.BundleEntryComponent entry : bundle.getEntry()) {
            if (notBlank(entry.getFullUrl())) {
                prov.addTarget(new Reference(entry.getFullUrl()));
            }
        }

        String modelName = notBlank(provenance.modelName()) ? provenance.modelName().trim() : "unknown-model";
        String promptVersion = notBlank(provenance.promptVersion()) ? provenance.promptVersion().trim() : "v1.0";
        String pagesText = provenance.pageNumbers().isEmpty()
                ? "unspecified"
                : provenance.pageNumbers().stream().map(String::valueOf).reduce((a, b) -> a + "," + b).orElse("unspecified");

        prov.addExtension(PROVENANCE_EXT_PROMPT_VERSION, new StringType(promptVersion));
        prov.addExtension(PROVENANCE_EXT_PAGE_NUMBERS, new StringType(pagesText));

        prov.addAgent()
                .setType(new CodeableConcept().addCoding(new Coding()
                        .setSystem("http://terminology.hl7.org/CodeSystem/provenance-participant-type")
                        .setCode("assembler")
                        .setDisplay("Assembler")))
                .setWho(new Reference().setDisplay("doc-to-fhir (" + modelName + ", prompt=" + promptVersion + ")"));

        Provenance.ProvenanceEntityComponent entity = prov.addEntity()
                .setRole(Provenance.ProvenanceEntityRole.SOURCE);
        Reference what = new Reference();
        if (notBlank(provenance.filename())) {
            what.setDisplay(provenance.filename().trim() + " [pages: " + pagesText + "]");
        } else {
            what.setDisplay("source document [pages: " + pagesText + "]");
        }
        if (notBlank(provenance.documentSha256())) {
            what.setIdentifier(new Identifier()
                    .setSystem("urn:ietf:rfc:6234:sha256")
                    .setValue(provenance.documentSha256().trim()));
        }
        entity.setWhat(what);

        String summary = "Extracted from %s (pages %s, SHA-256: %s) by doc-to-fhir using %s (prompt %s) at %s".formatted(
                notBlank(provenance.filename()) ? provenance.filename().trim() : "source document",
                pagesText,
                notBlank(provenance.documentSha256()) ? provenance.documentSha256().trim() : "unknown",
                modelName,
                promptVersion,
                provenance.extractedAt().toString()
        );
        setNarrative(prov, summary);
        return prov;
    }

    private ObservationCategory classifyCategory(ClinicalExtractionResult.ObservationItem item) {
        if (item.testName() == null) return ObservationCategory.LABORATORY;
        String name = item.testName().toLowerCase(Locale.ROOT);
        if (name.contains("echocardiogram") || name.contains("tte") || name.contains("tee")
                || name.contains("lvef") || name.contains("ejection fraction")
                || name.contains("cavity size") || name.contains("wall motion")
                || name.contains("regurgitation") || name.contains("stenosis")
                || name.contains("pericardial") || name.contains("effusion")
                || name.contains("radiograph") || name.contains("x-ray") || name.contains("xray")
                || name.contains("cxr") || name.contains("ultrasound") || name.contains("mammogram")
                || name.contains("angiogram") || name.contains("doppler")
                || name.contains("impression") || name.contains("consolidation")
                || name.contains("infiltrate") || name.contains("atelectasis")
                || name.contains("pneumothorax") || name.contains("cardiomegaly")
                || name.matches(".*\\b(ct|mri)\\b.*")) {
            return ObservationCategory.IMAGING;
        }
        if (name.contains("electrocardiogram") || name.contains("holter")
                || name.contains("stress test") || name.contains("qtc")
                || name.contains("qt interval") || name.contains("sinus rhythm")
                || name.contains("fibrillation") || name.contains("flutter")
                || name.contains("bundle branch") || name.matches(".*\\b(ecg|ekg)\\b.*")) {
            return ObservationCategory.PROCEDURE;
        }
        if (name.contains("general appearance") || name.contains("cardiovascular")
                || name.contains("pulmonary") || name.contains("extremities")
                || name.contains("neurologic") || name.contains("heent")
                || name.contains("abdomen") || name.contains("abdominal")
                || name.contains("musculoskeletal") || name.contains("psychiatric")
                || name.contains("physical exam") || name.contains("review of systems")) {
            return ObservationCategory.EXAM;
        }
        if (name.contains("blood pressure")
                || name.contains("heart rate")
                || name.contains("pulse")
                || name.contains("respiratory rate")
                || name.contains("temperature")
                || name.contains("spo2")
                || name.contains("oxygen saturation")
                || name.contains("body weight")
                || name.contains("weight")
                || name.contains("body height")
                || name.contains("height")
                || name.contains("bmi")) {
            return ObservationCategory.VITAL_SIGNS;
        }
        return ObservationCategory.LABORATORY;
    }

    private void applyCategory(Observation obs, ObservationCategory category) {
        obs.addCategory(new CodeableConcept().addCoding(new Coding()
                .setSystem(OBSERVATION_CATEGORY_SYSTEM)
                .setCode(category.code)
                .setDisplay(category.display)));
    }

    private boolean isLvefTest(String testName) {
        if (!notBlank(testName)) return false;
        String name = testName.toLowerCase(Locale.ROOT);
        return name.contains("lvef") || name.contains("ejection fraction");
    }

    private boolean isReducedLvef(ClinicalExtractionResult.ObservationItem item) {
        if (item.testName() == null) return false;
        String name = item.testName().toLowerCase(Locale.ROOT);
        if (!(name.contains("echocardiogram") || name.contains("tte") || isLvefTest(name))) {
            return false;
        }
        String raw = item.valueAsText();
        if (!notBlank(raw)) return false;
        String numericStr = raw.replace("%", "").trim();
        BigDecimal val = tryParseDecimal(numericStr);
        return val != null && val.compareTo(BigDecimal.valueOf(50)) < 0;
    }

    private void applyStructuredTiming(MedicationStatement med, Dosage dosage, String rawFrequency) {
        Timing timing = new Timing();
        String cleaned = rawFrequency;

        Matcher durationMatcher = FOR_DURATION_PATTERN.matcher(cleaned);
        if (durationMatcher.find()) {
            BigDecimal amount = tryParseDecimal(durationMatcher.group(1));
            String unitWord = durationMatcher.group(2).toLowerCase(Locale.ROOT);
            if (amount != null) {
                String ucumCode = switch (unitWord) {
                    case "day", "days" -> "d";
                    case "week", "weeks" -> "wk";
                    case "month", "months" -> "mo";
                    default -> null;
                };
                Duration bounds = new Duration();
                bounds.setValue(amount);
                bounds.setUnit(unitWord);
                if (ucumCode != null) {
                    bounds.setSystem(UCUM_SYSTEM);
                    bounds.setCode(ucumCode);
                }
                timing.getRepeat().setBounds(bounds);
            }
            cleaned = (cleaned.substring(0, durationMatcher.start()) + cleaned.substring(durationMatcher.end())).trim();
        }

        Matcher noteMatcher = PAREN_NOTE_PATTERN.matcher(cleaned);
        while (noteMatcher.find()) {
            String note = noteMatcher.group(1).trim();
            if (!note.isEmpty()) {
                med.addNote(new Annotation().setText(note));
            }
        }
        cleaned = PAREN_NOTE_PATTERN.matcher(cleaned).replaceAll(" ").replaceAll("\\s+", " ").trim();

        if (!cleaned.isEmpty()) {
            timing.setCode(new CodeableConcept().setText(cleaned));
        }
        if (timing.hasCode() || timing.hasRepeat()) {
            dosage.setTiming(timing);
        }
    }

    private Icd10Mapping lookupCanonicalIcd10(String name) {
        if (!notBlank(name)) return null;
        String n = name.trim().toLowerCase(Locale.ROOT);
        if (n.contains("dyspnea") || n.contains("shortness of breath")) {
            return new Icd10Mapping("R06.02", "Shortness of breath");
        }
        if (n.contains("edema") && (n.contains("lower-extremity") || n.contains("lower extremity") || n.contains("peripheral") || n.contains("pedal"))) {
            return new Icd10Mapping("R60.0", "Localized edema");
        }
        if (n.contains("elevated") && n.contains("blood pressure")) {
            return new Icd10Mapping("R03.0", "Elevated blood-pressure reading, without diagnosis of hypertension");
        }
        return null;
    }

    private RxNormMapping lookupRxNorm(String name) {
        if (!notBlank(name)) return null;
        String lower = name.trim().toLowerCase(Locale.ROOT);
        for (Map.Entry<String, RxNormMapping> entry : RXNORM_BY_DRUG.entrySet()) {
            if (lower.contains(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    private LoincMapping lookupCanonicalLoinc(String testName) {
        if (!notBlank(testName)) return null;
        String n = testName.trim().toLowerCase(Locale.ROOT);

        // Vital Signs
        if (n.contains("heart rate") || n.equals("pulse") || n.contains("pulse rate")) {
            return new LoincMapping("8867-4", "Heart rate");
        }
        if (n.contains("respiratory rate")) {
            return new LoincMapping("9279-1", "Respiratory rate");
        }
        if (n.contains("spo2") || n.contains("oxygen saturation")) {
            return new LoincMapping("59408-5", "Oxygen saturation in Arterial blood by Pulse oximetry");
        }
        if (n.contains("temperature")) {
            return new LoincMapping("8310-5", "Body temperature");
        }
        if (n.contains("body weight") || n.equals("weight")) {
            return new LoincMapping("29463-7", "Body weight");
        }
        if (n.contains("body height") || n.equals("height")) {
            return new LoincMapping("8302-2", "Body height");
        }
        if (n.equals("bmi") || n.contains("body mass index")) {
            return new LoincMapping("39156-5", "Body mass index (BMI) [Ratio]");
        }

        // Cardiac / Diagnostic
        if (isLvefTest(n)) {
            return new LoincMapping("10230-1", "Left ventricular Ejection fraction");
        }
        if (n.contains("qtc") || n.contains("qt interval")) {
            return new LoincMapping("8636-3", "Q-T interval corrected");
        }
        if (n.contains("blood culture")) {
            return new LoincMapping("600-7", "Bacteria identified in Blood by Culture");
        }

        // Urinalysis
        if (n.contains("leukocyte esterase")) {
            return new LoincMapping("5799-2", "Leukocytes [#/area] in Urine by Test strip");
        }
        if (n.contains("nitrite")) {
            return new LoincMapping("5802-4", "Nitrite [Presence] in Urine by Test strip");
        }
        boolean isUrine = n.contains("urine") || n.contains("urinalysis") || n.startsWith("ua ");
        if (isUrine) {
            if (n.contains("protein")) return new LoincMapping("5804-0", "Protein [Mass/volume] in Urine by Test strip");
            if (n.contains("glucose")) return new LoincMapping("5792-7", "Glucose [Mass/volume] in Urine by Test strip");
            if (n.contains("ketone")) return new LoincMapping("5797-6", "Ketones [Mass/volume] in Urine by Test strip");
            if (n.contains("blood") || n.contains("hemoglobin")) return new LoincMapping("5794-3", "Hemoglobin [Presence] in Urine by Test strip");
            if (n.contains("ph")) return new LoincMapping("5803-2", "pH of Urine by Test strip");
            if (n.contains("specific gravity")) return new LoincMapping("5811-5", "Specific gravity of Urine by Test strip");
        }
        return null;
    }

    private Quantity buildQuantity(BigDecimal value, String rawUnit) {
        Quantity qty = new Quantity().setValue(value);
        if (notBlank(rawUnit)) {
            String trimmedUnit = rawUnit.trim();
            String ucumCode = toUcumCode(trimmedUnit);
            // Match annotated eGFR unit with {1.73_m2} so HAPI UCUM check stays clean
            qty.setUnit("mL/min/{1.73_m2}".equals(ucumCode) ? "mL/min/{1.73_m2}" : trimmedUnit);
            if (ucumCode != null) {
                qty.setSystem(UCUM_SYSTEM);
                qty.setCode(ucumCode);
            }
        }
        return qty;
    }

    private String toUcumCode(String unit) {
        if (!notBlank(unit)) return null;
        return switch (unit.trim().toLowerCase(Locale.ROOT)) {
            case "mmhg" -> "mm[Hg]";
            case "ml/min/1.73m2", "ml/min/1.73m^2", "ml/min/{1.73_m2}" -> "mL/min/{1.73_m2}";
            case "bpm", "/min" -> "/min";
            case "c", "°c" -> "Cel";
            case "f", "°f" -> "[degF]";
            case "%" -> "%";
            case "mg/dl" -> "mg/dL";
            case "g/dl" -> "g/dL";
            case "ng/dl" -> "ng/dL";
            case "ng/ml" -> "ng/mL";
            case "ng/l" -> "ng/L";
            case "pg/ml" -> "pg/mL";
            case "mmol/l" -> "mmol/L";
            case "mmol" -> "mmol";
            case "meq/l" -> "meq/L";
            case "meq" -> "meq";
            case "u/l" -> "U/L";
            case "iu/l" -> "[IU]/L";
            case "uiu/ml", "µiu/ml" -> "u[IU]/mL";
            case "10^3/ul", "10^3/µl", "x10^3/ul", "k/ul", "k/µl", "10*3/ul" -> "10*3/uL";
            case "10^6/ul", "10^6/µl", "x10^6/ul", "m/ul", "m/µl", "10*6/ul" -> "10*6/uL";
            case "cells/ul", "cells/µl", "/ul" -> "/uL";
            case "mg/24h" -> "mg/(24.h)";
            case "mg" -> "mg";
            case "g" -> "g";
            case "mcg", "µg", "ug" -> "ug";
            case "ml" -> "mL";
            case "l" -> "L";
            case "kg" -> "kg";
            case "cm" -> "cm";
            case "lb", "lbs" -> "[lb_av]";
            case "in" -> "[in_i]";
            case "s", "sec" -> "s";
            case "ms", "msec" -> "ms";
            case "fl" -> "fL";
            case "pg" -> "pg";
            default -> null;
        };
    }

    private enum ObservationCategory {
        VITAL_SIGNS("vital-signs", "Vital Signs"),
        LABORATORY("laboratory", "Laboratory"),
        IMAGING("imaging", "Imaging"),
        PROCEDURE("procedure", "Procedure"),
        EXAM("exam", "Exam");

        final String code;
        final String display;

        ObservationCategory(String code, String display) {
            this.code = code;
            this.display = display;
        }
    }

    private record LoincMapping(String code, String display) {}

    private record Icd10Mapping(String code, String display) {}

    private record RxNormMapping(String rxcui, String display) {}

    private String bpGroupKey(String effectiveDate) {
        return notBlank(effectiveDate) ? effectiveDate.trim() : "";
    }

    private static final class BpGroup {
        final Deque<ClinicalExtractionResult.ObservationItem> systolic = new ArrayDeque<>();
        final Deque<ClinicalExtractionResult.ObservationItem> diastolic = new ArrayDeque<>();
    }

    private void addEntry(Bundle bundle, String fullUrl, Resource resource) {
        bundle.addEntry()
                .setFullUrl(fullUrl)
                .setResource(resource);
    }

    private void setNarrative(DomainResource resource, String summary) {
        String text = notBlank(summary) ? summary.trim() : resource.fhirType();
        Narrative narrative = new Narrative();
        narrative.setStatus(Narrative.NarrativeStatus.GENERATED);
        narrative.setDivAsString("<div xmlns=\"http://www.w3.org/1999/xhtml\"><p>" + escapeXml(text) + "</p></div>");
        resource.setText(narrative);
    }

    private String escapeXml(String input) {
        return input
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }

    private boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private boolean isIsoDate(String s) {
        return s.trim().matches("^\\d{4}-\\d{2}-\\d{2}$");
    }

    private boolean isIsoDateOrDateTime(String s) {
        return s.trim().matches("^\\d{4}-\\d{2}-\\d{2}(T\\d{2}:\\d{2}(:\\d{2})?.*)?$");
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