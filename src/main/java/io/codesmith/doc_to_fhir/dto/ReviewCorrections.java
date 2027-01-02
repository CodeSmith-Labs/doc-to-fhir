package io.codesmith.doc_to_fhir.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * Optional human-supplied corrections collected during review.
 * All fields are optional; only non-blank values are applied.
 */
public record ReviewCorrections(
        @Size(max = 64) String patientMrn,
        @Size(max = 32) String patientDob,
        @Size(max = 100) List<@Valid ObservationFix> observations
) {
    public boolean hasAny() {
        boolean hasMrn = patientMrn != null && !patientMrn.isBlank();
        boolean hasDob = patientDob != null && !patientDob.isBlank();
        boolean hasObs = observations != null && observations.stream().anyMatch(obs -> obs != null && obs.hasAny());
        return hasMrn || hasDob || hasObs;
    }

    public record ObservationFix(
            @Size(max = 128) String observationId,
            @Size(max = 256) String testName,
            @Size(max = 32) String effectiveDate,
            @Size(max = 64) String code,
            @Size(max = 256) String value
    ) {
        public boolean hasAny() {
            return notBlank(effectiveDate) || notBlank(code) || notBlank(value);
        }

        private static boolean notBlank(String s) {
            return s != null && !s.isBlank();
        }
    }
}
