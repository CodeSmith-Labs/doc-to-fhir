package io.codesmith.doc_to_fhir.services;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.DefaultProfileValidationSupport;
import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.context.support.ValidationSupportContext;
import ca.uhn.fhir.validation.FhirValidator;
import ca.uhn.fhir.validation.ResultSeverityEnum;
import ca.uhn.fhir.validation.ValidationResult;
import io.codesmith.doc_to_fhir.dto.ValidationReport;
import org.hl7.fhir.common.hapi.validation.support.CommonCodeSystemsTerminologyService;
import org.hl7.fhir.common.hapi.validation.support.InMemoryTerminologyServerValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.UnknownCodeSystemWarningValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.common.hapi.validation.validator.FhirInstanceValidator;
import org.hl7.fhir.r4.model.Bundle;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;

/**
 * Author: subramanyamadimulam
 * Date: 26/12/26
 */

@Service
public class FhirValidationService {

    private static final Set<String> OFFLINE_EXTERNAL_CODE_SYSTEMS = Set.of(
            "http://loinc.org",
            "http://hl7.org/fhir/sid/icd-10-cm",
            "http://www.nlm.nih.gov/research/umls/rxnorm",
            "https://vaultintake.codesmith.io/local-code"
    );

    private final FhirValidator validator;

    public FhirValidationService(FhirContext ctx) {
        // Large external code systems (LOINC, ICD-10-CM) are not bundled offline;
        // downgrade only those known canonical URIs to INFORMATION so typos still warn.
        UnknownCodeSystemWarningValidationSupport externalSystemSupport =
                new UnknownCodeSystemWarningValidationSupport(ctx) {
                    @Override
                    public boolean isCodeSystemSupported(ValidationSupportContext context, String theSystem) {
                        return theSystem != null && OFFLINE_EXTERNAL_CODE_SYSTEMS.contains(theSystem);
                    }
                };
        externalSystemSupport.setAllowNonExistentCodeSystem(true);
        externalSystemSupport.setNonExistentCodeSystemSeverity(IValidationSupport.IssueSeverity.INFORMATION);

        ValidationSupportChain supportChain = new ValidationSupportChain(
                new DefaultProfileValidationSupport(ctx),
                new InMemoryTerminologyServerValidationSupport(ctx),
                new CommonCodeSystemsTerminologyService(ctx),
                externalSystemSupport
        );
        FhirInstanceValidator instanceValidator = new FhirInstanceValidator(supportChain);
        this.validator = ctx.newValidator().registerValidatorModule(instanceValidator);
    }

    public ValidationReport validate(Bundle bundle) {
        ValidationResult result = validator.validateWithResult(bundle);
        List<String> issues = result.getMessages().stream()
                .filter(m -> m.getSeverity() != ResultSeverityEnum.INFORMATION)
                // Standard HL7 US Core eGFR UCUM code mL/min/{1.73_m2} always triggers a generic annotation advisory
                .filter(m -> !(m.getSeverity() == ResultSeverityEnum.WARNING
                        && m.getMessage() != null
                        && m.getMessage().contains("{1.73_m2}")
                        && m.getMessage().contains("Best Practice is not to depend on annotations")))
                .map(m -> "[%s] %s (%s)".formatted(m.getSeverity(), m.getMessage(), m.getLocationString()))
                .toList();
        return new ValidationReport(result.isSuccessful(), issues);
    }
}
