package io.codesmith.doc_to_fhir.utils;

import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Author: subramanyamadimulam
 * Date: 23/12/26
 */

public final class ClinicalMergeService {

    public static ClinicalExtractionResult merge(List<ClinicalExtractionResult> pages) {
        if (pages == null || pages.isEmpty()) {
            throw new IllegalArgumentException("No page results to merge");
        }

        // First non-null document metadata wins
        String docType = pages.stream().map(ClinicalExtractionResult::documentType)
                .filter(Objects::nonNull).findFirst().orElse("OTHER");
        String docDate = pages.stream().map(ClinicalExtractionResult::documentDate)
                .filter(Objects::nonNull).findFirst().orElse(null);

        // Merge PatientInfo field-by-field (fill nulls from later pages)
        ClinicalExtractionResult.PatientInfo patient = new ClinicalExtractionResult.PatientInfo(
                firstNonNull(pages, r -> r.patient() == null ? null : r.patient().fullName()),
                firstNonNull(pages, r -> r.patient() == null ? null : r.patient().dob()),
                firstNonNull(pages, r -> r.patient() == null ? null : r.patient().gender()),
                firstNonNull(pages, r -> r.patient() == null ? null : r.patient().mrn())
        );

        ClinicalExtractionResult.ProviderInfo provider = new ClinicalExtractionResult.ProviderInfo(
                firstNonNull(pages, r -> r.provider() == null ? null : r.provider().name()),
                firstNonNull(pages, r -> r.provider() == null ? null : r.provider().facility()),
                firstNonNull(pages, r -> r.provider() == null ? null : r.provider().npi())
        );

        // Deduplicate lists across pages using natural keys
        List<ClinicalExtractionResult.ObservationItem> observations = dedupe(
                pages.stream().flatMap(r -> r.observations().stream()).toList(),
                o -> (o.testName() + "|" + o.valueAsText() + "|" + o.effectiveDate()).toLowerCase()
        );
        List<ClinicalExtractionResult.ConditionItem> conditions = dedupe(
                pages.stream().flatMap(r -> r.conditions().stream()).toList(),
                c -> (c.name() + "|" + c.printedIcd10()).toLowerCase()
        );
        List<ClinicalExtractionResult.MedicationItem> medications = dedupe(
                pages.stream().flatMap(r -> r.medications().stream()).toList(),
                m -> (m.name() + "|" + m.dose() + "|" + m.frequency()).toLowerCase()
        );

        double avgConfidence = pages.stream()
                .mapToDouble(ClinicalExtractionResult::confidence)
                .average().orElse(0.0);

        List<String> warnings = pages.stream()
                .flatMap(r -> r.warnings().stream())
                .distinct()
                .toList();

        return new ClinicalExtractionResult(
                docType, docDate, avgConfidence, warnings,
                patient, provider, observations, conditions, medications
        );
    }

    private static <T> List<T> dedupe(List<T> items, java.util.function.Function<T, String> keyFn) {
        Map<String, T> seen = new LinkedHashMap<>();
        for (T item : items) {
            seen.putIfAbsent(keyFn.apply(item), item);
        }
        return List.copyOf(seen.values());
    }

    private static String firstNonNull(List<ClinicalExtractionResult> pages,
                                java.util.function.Function<ClinicalExtractionResult, String> fn) {
        return pages.stream().map(fn).filter(Objects::nonNull).findFirst().orElse(null);
    }
}
