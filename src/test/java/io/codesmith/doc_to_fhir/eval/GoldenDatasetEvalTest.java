package io.codesmith.doc_to_fhir.eval;

import ca.uhn.fhir.context.FhirContext;
import io.codesmith.doc_to_fhir.config.ExtractionProperties;
import io.codesmith.doc_to_fhir.domain.TriageOutcome;
import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import io.codesmith.doc_to_fhir.dto.ClinicalSanityReport;
import io.codesmith.doc_to_fhir.dto.ExtractionProvenance;
import io.codesmith.doc_to_fhir.dto.ValidationReport;
import io.codesmith.doc_to_fhir.services.ClinicalMapperService;
import io.codesmith.doc_to_fhir.services.ClinicalSanityValidator;
import io.codesmith.doc_to_fhir.services.FhirValidationService;
import io.codesmith.doc_to_fhir.services.TriageService;
import io.codesmith.doc_to_fhir.utils.ClinicalMergeService;
import org.hl7.fhir.r4.model.Bundle;
import org.hl7.fhir.r4.model.Condition;
import org.hl7.fhir.r4.model.Observation;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Golden-dataset regression evaluation harness (run via {@code mvn test -Peval}).
 */
class GoldenDatasetEvalTest {

    private final JsonMapper jsonMapper = JsonMapper.builder().build();
    private final ClinicalSanityValidator sanityValidator = new ClinicalSanityValidator();
    private final ClinicalMapperService mapper = new ClinicalMapperService();
    private final FhirValidationService fhirValidator = new FhirValidationService(FhirContext.forR4());
    private final TriageService triageService = new TriageService(new ExtractionProperties());

    @Test
    void evaluatesGoldenClinicalDataset() throws Exception {
        Resource[] fixtures = new PathMatchingResourcePatternResolver().getResources("classpath:eval/*.json");
        assertTrue(fixtures.length >= 5, "Expected at least 5 golden evaluation fixtures");

        int totalExpectedCodes = 0;
        int matchedCodes = 0;
        int falsePositiveCodes = 0;
        int totalExpectedDates = 0;
        int matchedDates = 0;
        int dateBleeds = 0;
        int fhirValidCount = 0;
        int triageMatches = 0;
        List<Double> latenciesMs = new ArrayList<>();

        System.out.println("\n=== doc-to-fhir Golden Dataset Evaluation ===");
        for (Resource fixture : fixtures) {
            EvalCase evalCase = jsonMapper.readValue(fixture.getInputStream(), EvalCase.class);
            long t0 = System.nanoTime();

            ClinicalExtractionResult merged = ClinicalMergeService.merge(evalCase.pages());
            ClinicalSanityReport sanity = sanityValidator.validate(merged);
            List<Integer> pageNumbers = IntStream.rangeClosed(1, evalCase.pages().size()).boxed().toList();
            ExtractionProvenance prov = new ExtractionProvenance(
                    "eval-sha256-" + evalCase.caseId(),
                    evalCase.caseId() + ".pdf",
                    "golden-eval",
                    Instant.now(),
                    pageNumbers,
                    "v1.0",
                    evalCase.tenantId()
            );
            Bundle bundle = mapper.toFhirBundle(merged, prov);
            ValidationReport fhirReport = fhirValidator.validate(bundle);
            TriageService.TriageDecision decision = triageService.evaluate(merged, fhirReport, sanity);

            double elapsedMs = (System.nanoTime() - t0) / 1_000_000.0;
            latenciesMs.add(elapsedMs / Math.max(1, evalCase.pages().size()));

            Set<String> actualLoinc = bundle.getEntry().stream()
                    .filter(Objects::nonNull)
                    .map(entry -> entry.getResource())
                    .filter(Observation.class::isInstance)
                    .map(Observation.class::cast)
                    .flatMap(o -> o.getCode().getCoding().stream())
                    .filter(c -> "http://loinc.org".equals(c.getSystem()))
                    .map(c -> c.getCode())
                    .collect(Collectors.toSet());

            Set<String> actualIcd = bundle.getEntry().stream()
                    .filter(Objects::nonNull)
                    .map(entry -> entry.getResource())
                    .filter(Condition.class::isInstance)
                    .map(Condition.class::cast)
                    .flatMap(c -> c.getCode().getCoding().stream())
                    .filter(cd -> "http://hl7.org/fhir/sid/icd-10-cm".equals(cd.getSystem()))
                    .map(cd -> cd.getCode())
                    .collect(Collectors.toSet());

            Set<String> expectedLoincSet = Set.copyOf(evalCase.expectedLoincCodes());
            Set<String> expectedIcdSet = Set.copyOf(evalCase.expectedIcd10Codes());
            for (String code : expectedLoincSet) {
                totalExpectedCodes++;
                if (actualLoinc.contains(code)) matchedCodes++;
            }
            for (String code : actualLoinc) {
                if (!expectedLoincSet.contains(code)) falsePositiveCodes++;
            }
            for (String code : expectedIcdSet) {
                totalExpectedCodes++;
                if (actualIcd.contains(code)) matchedCodes++;
            }
            for (String code : actualIcd) {
                if (!expectedIcdSet.contains(code)) falsePositiveCodes++;
            }

            Map<String, String> actualDates = bundle.getEntry().stream()
                    .filter(Objects::nonNull)
                    .map(entry -> entry.getResource())
                    .filter(Observation.class::isInstance)
                    .map(Observation.class::cast)
                    .filter(o -> o.hasEffectiveDateTimeType())
                    .collect(Collectors.toMap(
                            o -> o.getCode().getText(),
                            o -> o.getEffectiveDateTimeType().getValueAsString(),
                            (a, b) -> a
                    ));

            for (Map.Entry<String, String> e : evalCase.expectedObservationDates().entrySet()) {
                totalExpectedDates++;
                String actual = actualDates.get(e.getKey());
                if (e.getValue().equals(actual)) {
                    matchedDates++;
                } else {
                    dateBleeds++;
                }
            }

            if (fhirReport.valid()) fhirValidCount++;
            if (evalCase.expectedTriage() == decision.outcome()) triageMatches++;

            System.out.printf("  %-28s triage=%-13s (expected=%-13s) fhirValid=%-5s latency=%.2fms/pg%n",
                    evalCase.caseId(), decision.outcome(), evalCase.expectedTriage(),
                    fhirReport.valid(), elapsedMs / Math.max(1, evalCase.pages().size()));
        }

        Collections.sort(latenciesMs);
        double p50 = percentile(latenciesMs, 50);
        double p95 = percentile(latenciesMs, 95);
        double codeRecall = totalExpectedCodes == 0 ? 100.0 : (100.0 * matchedCodes / totalExpectedCodes);
        double codePrecision = (matchedCodes + falsePositiveCodes) == 0 ? 100.0
                : (100.0 * matchedCodes / (matchedCodes + falsePositiveCodes));
        double dateRecall = totalExpectedDates == 0 ? 100.0 : (100.0 * matchedDates / totalExpectedDates);
        double fhirPassRate = 100.0 * fhirValidCount / fixtures.length;
        double triageAcc = 100.0 * triageMatches / fixtures.length;

        System.out.printf("Summary: cases=%d | Precision=%.1f%% (FP=%d) | Recall=%.1f%% (%d/%d) | LOINC/ICD10 match=%.1f%% | Date recall=%.1f%% (bleeds=%d) | FHIR valid=%.1f%% | Triage acc=%.1f%% | p50=%.2fms | p95=%.2fms%n%n",
                fixtures.length, codePrecision, falsePositiveCodes, codeRecall, matchedCodes, totalExpectedCodes,
                codeRecall, dateRecall, dateBleeds, fhirPassRate, triageAcc, p50, p95);

        assertEquals(0, dateBleeds, "Cross-section date bleed detected");
        assertEquals(100.0, codePrecision, "Expected 100% field precision on golden dataset");
        assertEquals(100.0, codeRecall, "Expected 100% LOINC/ICD-10 recall on golden dataset");
        assertEquals(100.0, fhirPassRate, "Expected 100% HAPI FHIR validity on golden dataset");
        assertEquals(100.0, triageAcc, "Expected 100% triage routing accuracy on golden dataset");
    }

    private double percentile(List<Double> sorted, int pct) {
        if (sorted.isEmpty()) return 0.0;
        int idx = (int) Math.ceil((pct / 100.0) * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, idx)));
    }

    private record EvalCase(
            String caseId,
            String tenantId,
            TriageOutcome expectedTriage,
            List<String> expectedLoincCodes,
            List<String> expectedIcd10Codes,
            Map<String, String> expectedObservationDates,
            List<ClinicalExtractionResult> pages
    ) {}
}
