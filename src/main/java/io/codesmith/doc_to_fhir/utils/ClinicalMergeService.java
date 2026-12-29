package io.codesmith.doc_to_fhir.utils;

import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.ConditionItem;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.MedicationItem;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult.ObservationItem;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Author: subramanyamadimulam
 * Date: 23/12/26
 */

public final class ClinicalMergeService {

    private static final Pattern QUALIFIER_NOISE = Pattern.compile(
            "\\b(mild|moderate|severe|acute|chronic|acute-on-chronic|decompensated|primary|essential|native|idiopathic|controlled|uncontrolled|unspecified|right|left|bilateral|lower|upper|lobe|resolved|with|repletion|history|of|and|the|suspected|likely|probable)\\b"
    );
    private static final Pattern NUMERIC_DOSE = Pattern.compile("\\d+(?:\\.\\d+)?\\s*(mg|mcg|µg|ug|g|ml|l|meq|mmol|units?|iu|%)", Pattern.CASE_INSENSITIVE);

    /**
     * Canonical drug-class placeholder phrases mapped to specific member drugs.
     * Generic class entries are dropped whenever any member drug is also extracted.
     */
    private static final Map<String, Set<String>> DRUG_CLASS_MEMBERS = Map.ofEntries(
            Map.entry("beta-blocker", Set.of("carvedilol", "metoprolol", "bisoprolol", "atenolol", "labetalol", "propranolol", "nebivolol")),
            Map.entry("ace inhibitor", Set.of("lisinopril", "enalapril", "ramipril", "benazepril", "captopril", "quinapril", "perindopril")),
            Map.entry("arb", Set.of("losartan", "valsartan", "irbesartan", "olmesartan", "candesartan", "telmisartan")),
            Map.entry("loop diuretic", Set.of("furosemide", "bumetanide", "torsemide", "ethacrynic")),
            Map.entry("diuretic", Set.of("furosemide", "bumetanide", "torsemide", "hydrochlorothiazide", "chlorthalidone", "spironolactone", "eplerenone")),
            Map.entry("antimicrobial", Set.of("azithromycin", "amoxicillin", "ampicillin", "ceftriaxone", "cefepime", "cefazolin", "levofloxacin", "moxifloxacin", "ciprofloxacin", "vancomycin", "doxycycline", "piperacillin", "meropenem")),
            Map.entry("antibiotic", Set.of("azithromycin", "amoxicillin", "ampicillin", "ceftriaxone", "cefepime", "cefazolin", "levofloxacin", "moxifloxacin", "ciprofloxacin", "vancomycin", "doxycycline", "piperacillin", "meropenem")),
            Map.entry("statin", Set.of("atorvastatin", "rosuvastatin", "simvastatin", "pravastatin", "lovastatin")),
            Map.entry("sglt2 inhibitor", Set.of("empagliflozin", "dapagliflozin", "canagliflozin", "ertugliflozin")),
            Map.entry("anticoagulant", Set.of("apixaban", "rivaroxaban", "edoxaban", "dabigatran", "warfarin", "heparin", "enoxaparin")),
            Map.entry("antiplatelet", Set.of("aspirin", "clopidogrel", "ticagrelor", "prasugrel"))
    );

    private ClinicalMergeService() {}

    public static ClinicalExtractionResult merge(List<ClinicalExtractionResult> pages) {
        if (pages == null || pages.isEmpty()) {
            throw new IllegalArgumentException("No page results to merge");
        }

        // First non-blank document metadata wins
        String docType = firstNonBlank(pages, ClinicalExtractionResult::documentType);
        if (docType == null) {
            docType = "OTHER";
        }
        String docDate = firstNonBlank(pages, ClinicalExtractionResult::documentDate);

        // Merge PatientInfo field-by-field (fill blanks/nulls from later pages)
        ClinicalExtractionResult.PatientInfo patient = new ClinicalExtractionResult.PatientInfo(
                firstNonBlank(pages, r -> r.patient() == null ? null : r.patient().fullName()),
                firstNonBlank(pages, r -> r.patient() == null ? null : r.patient().dob()),
                firstNonBlank(pages, r -> r.patient() == null ? null : r.patient().gender()),
                firstNonBlank(pages, r -> r.patient() == null ? null : r.patient().mrn())
        );

        ClinicalExtractionResult.ProviderInfo provider = new ClinicalExtractionResult.ProviderInfo(
                firstNonBlank(pages, r -> r.provider() == null ? null : r.provider().name()),
                firstNonBlank(pages, r -> r.provider() == null ? null : r.provider().facility()),
                firstNonBlank(pages, r -> r.provider() == null ? null : r.provider().npi())
        );

        List<ObservationItem> observations = dedupe(
                pages.stream().filter(Objects::nonNull).flatMap(r -> r.observations().stream()).filter(Objects::nonNull).toList(),
                o -> key(o.testName(), o.valueAsText(), o.unit(), o.effectiveDate())
        );

        List<ConditionItem> conditions = mergeConditions(
                pages.stream().filter(Objects::nonNull).flatMap(r -> r.conditions().stream()).filter(Objects::nonNull).toList()
        );

        List<MedicationItem> medications = mergeMedications(
                pages.stream().filter(Objects::nonNull).flatMap(r -> r.medications().stream()).filter(Objects::nonNull).toList()
        );

        double avgConfidence = pages.stream()
                .filter(Objects::nonNull)
                .mapToDouble(ClinicalExtractionResult::confidence)
                .average().orElse(0.0);

        List<String> warnings = pages.stream()
                .filter(Objects::nonNull)
                .flatMap(r -> r.warnings().stream())
                .filter(w -> w != null && !w.isBlank())
                .map(String::trim)
                .distinct()
                .toList();

        return new ClinicalExtractionResult(
                docType, docDate, avgConfidence, warnings,
                patient, provider, observations, conditions, medications
        );
    }

    private static List<ConditionItem> mergeConditions(List<ConditionItem> raw) {
        Map<String, ConditionItem> merged = new LinkedHashMap<>();
        for (ConditionItem candidate : raw) {
            String conceptKey = conditionConceptKey(candidate);
            merged.merge(conceptKey, candidate, ClinicalMergeService::choosePreferredCondition);
        }
        return List.copyOf(merged.values());
    }

    private static ConditionItem choosePreferredCondition(ConditionItem existing, ConditionItem candidate) {
        boolean existingCoded = notBlank(existing.printedIcd10());
        boolean candidateCoded = notBlank(candidate.printedIcd10());

        // Prefer coded entry over uncoded narrative text
        ConditionItem primary;
        ConditionItem secondary;
        if (existingCoded != candidateCoded) {
            primary = candidateCoded ? candidate : existing;
            secondary = candidateCoded ? existing : candidate;
        } else if (candidate.confidence() > existing.confidence()) {
            primary = candidate;
            secondary = existing;
        } else {
            primary = existing;
            secondary = candidate;
        }

        // Clinical safety: resolved/inactive/remission supersedes active for the same acute episode
        String status = pickAuthoritativeStatus(existing.clinicalStatus(), candidate.clinicalStatus());
        String onset = notBlank(primary.onsetDate()) ? primary.onsetDate() : secondary.onsetDate();
        String icd = notBlank(primary.printedIcd10()) ? primary.printedIcd10() : secondary.printedIcd10();
        double confidence = Math.max(existing.confidence(), candidate.confidence());

        return new ConditionItem(primary.name(), icd, status, onset, confidence);
    }

    private static String pickAuthoritativeStatus(String s1, String s2) {
        int r1 = statusRank(s1);
        int r2 = statusRank(s2);
        if (r1 == 0 && r2 == 0) return null;
        return (r2 > r1 ? s2 : s1).trim().toLowerCase(Locale.ROOT);
    }

    private static int statusRank(String status) {
        if (!notBlank(status)) return 0;
        return switch (status.trim().toLowerCase(Locale.ROOT)) {
            case "resolved" -> 4;
            case "remission" -> 3;
            case "inactive" -> 2;
            case "recurrence", "relapse", "active" -> 1;
            default -> 0;
        };
    }

    private static String conditionConceptKey(ConditionItem item) {
        String name = item.name() == null ? "" : item.name().toLowerCase(Locale.ROOT);
        String icd = item.printedIcd10() == null ? "" : item.printedIcd10().trim().toUpperCase(Locale.ROOT);

        // Well-known high-frequency clinical concept buckets (aligns uncoded narrative + ICD-10-CM problem list)
        if (icd.startsWith("I50") || name.contains("heart failure") || name.contains("hfref") || name.contains("hfpef")) {
            return "concept:heart-failure";
        }
        if (icd.startsWith("I25") || name.contains("coronary artery disease") || name.contains("ischemic heart disease")
                || name.contains("atherosclerotic heart disease") || name.matches(".*\\bcad\\b.*")) {
            return "concept:cad";
        }
        if (icd.startsWith("I10") || name.contains("hypertension")) {
            return "concept:hypertension";
        }
        if (icd.startsWith("E11") || name.contains("type 2 diabetes") || name.contains("t2dm") || name.contains("diabetes mellitus type 2")) {
            return "concept:diabetes-t2";
        }
        if (icd.startsWith("N18.32") || (name.contains("chronic kidney disease") || name.contains("ckd")) && name.contains("3b")) {
            return "concept:ckd-3b";
        }
        if (icd.startsWith("N18.31") || (name.contains("chronic kidney disease") || name.contains("ckd")) && name.contains("3a")) {
            return "concept:ckd-3a";
        }
        if (icd.startsWith("J18") || name.contains("pneumonia")) {
            return "concept:pneumonia";
        }
        if (icd.startsWith("E87.6") || name.contains("hypokalemia")) {
            return "concept:hypokalemia";
        }
        if (notBlank(icd)) {
            return "icd:" + icd;
        }
        String normalized = QUALIFIER_NOISE.matcher(name.replaceAll("[^a-z0-9\\s-]", " "))
                .replaceAll(" ")
                .replaceAll("\\s+", " ")
                .trim();
        return "text:" + (normalized.isEmpty() ? key(item.name()) : normalized);
    }

    private static List<MedicationItem> mergeMedications(List<MedicationItem> raw) {
        // 1. Identify all specific drug base names present
        List<String> lowerNames = raw.stream()
                .map(m -> m.name() == null ? "" : m.name().trim().toLowerCase(Locale.ROOT))
                .toList();

        // 2. Drop generic drug-class placeholders when any specific drug in that class is present
        List<MedicationItem> filtered = new ArrayList<>();
        for (MedicationItem med : raw) {
            if (isSupersededDrugClass(med.name(), lowerNames)) {
                continue;
            }
            filtered.add(med);
        }

        // 3. Deduplicate by normalized base drug name, keeping the entry with the richest concrete dosing
        Map<String, MedicationItem> merged = new LinkedHashMap<>();
        for (MedicationItem candidate : filtered) {
            String medKey = normalizeMedicationName(candidate.name());
            merged.merge(medKey, candidate, ClinicalMergeService::choosePreferredMedication);
        }
        return List.copyOf(merged.values());
    }

    private static boolean isSupersededDrugClass(String name, List<String> allLowerNames) {
        if (!notBlank(name)) return false;
        String lower = name.trim().toLowerCase(Locale.ROOT);
        for (Map.Entry<String, Set<String>> entry : DRUG_CLASS_MEMBERS.entrySet()) {
            String classPhrase = entry.getKey();
            boolean matchesClass = lower.contains(classPhrase)
                    || (classPhrase.equals("beta-blocker") && lower.contains("beta blocker"));
            if (!matchesClass) {
                continue;
            }
            // Ensure it isn't itself a specific member drug
            boolean isMember = entry.getValue().stream().anyMatch(lower::contains);
            if (isMember) {
                return false;
            }
            boolean specificPresent = allLowerNames.stream()
                    .anyMatch(other -> entry.getValue().stream().anyMatch(other::contains));
            if (specificPresent) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeMedicationName(String name) {
        if (!notBlank(name)) return "";
        // Strip parentheticals and extra whitespace so "Furosemide (Lasix)" matches "furosemide"
        return name.toLowerCase(Locale.ROOT)
                .replaceAll("\\([^)]*\\)", " ")
                .replaceAll("[^a-z0-9\\s-]", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    private static MedicationItem choosePreferredMedication(MedicationItem existing, MedicationItem candidate) {
        int existingScore = medicationRichnessScore(existing);
        int candidateScore = medicationRichnessScore(candidate);
        if (candidateScore > existingScore) {
            return candidate;
        }
        if (existingScore > candidateScore) {
            return existing;
        }
        return candidate.confidence() > existing.confidence() ? candidate : existing;
    }

    private static int medicationRichnessScore(MedicationItem m) {
        int score = 0;
        if (notBlank(m.dose())) {
            score += NUMERIC_DOSE.matcher(m.dose()).find() ? 4 : 1;
        }
        if (notBlank(m.route())) score += 2;
        if (notBlank(m.frequency())) score += 2;
        if (notBlank(m.status())) score += 1;
        return score;
    }

    private static <T> List<T> dedupe(List<T> items, Function<T, String> keyFn) {
        Map<String, T> seen = new LinkedHashMap<>();
        for (T item : items) {
            seen.putIfAbsent(keyFn.apply(item), item);
        }
        return List.copyOf(seen.values());
    }

    private static String firstNonBlank(List<ClinicalExtractionResult> pages,
                                        Function<ClinicalExtractionResult, String> fn) {
        return pages.stream()
                .filter(Objects::nonNull)
                .map(fn)
                .filter(s -> s != null && !s.isBlank())
                .map(String::trim)
                .findFirst()
                .orElse(null);
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static String key(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append('|');
            if (parts[i] != null) {
                sb.append(parts[i].trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT));
            }
        }
        return sb.toString();
    }
}
