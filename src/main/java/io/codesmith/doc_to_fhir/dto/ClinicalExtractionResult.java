package io.codesmith.doc_to_fhir.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;

/**
 * Author: subramanyamadimulam
 * Date: 23/12/26
 */

@JsonIgnoreProperties(ignoreUnknown = true)
public record ClinicalExtractionResult(
        @JsonProperty("document_type") String documentType,
        @JsonProperty("document_date") String documentDate,
        double confidence,
        List<String> warnings,
        PatientInfo patient,
        ProviderInfo provider,
        List<ObservationItem> observations,
        List<ConditionItem> conditions,
        List<MedicationItem> medications
) {
    // Compact constructor guarantees non-null lists for safer downstream mapping
    public ClinicalExtractionResult {
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        observations = observations == null ? List.of() : List.copyOf(observations);
        conditions = conditions == null ? List.of() : List.copyOf(conditions);
        medications = medications == null ? List.of() : List.copyOf(medications);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PatientInfo(
            @JsonProperty("full_name") String fullName,
            String dob,
            String gender,
            String mrn
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ProviderInfo(
            String name,
            String facility,
            String npi
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ObservationItem(
            @JsonProperty("test_name") String testName,
            @JsonProperty("printed_code") String printedCode,
            Object value, // accepts JSON string or number (e.g., 120 or "Positive")
            String unit,
            @JsonProperty("reference_range") String referenceRange,
            String interpretation,
            @JsonProperty("effective_date") String effectiveDate,
            double confidence
    ) {
        public String valueAsText() {
            return value == null ? null : String.valueOf(value);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ConditionItem(
            String name,
            @JsonProperty("printed_icd10") String printedIcd10,
            @JsonProperty("clinical_status") String clinicalStatus,
            @JsonProperty("onset_date") String onsetDate,
            double confidence
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MedicationItem(
            String name,
            String dose,
            String route,
            String frequency,
            String status,
            double confidence
    ) {}
}
