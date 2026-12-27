package io.codesmith.doc_to_fhir.services;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.DefaultProfileValidationSupport;
import ca.uhn.fhir.validation.FhirValidator;
import ca.uhn.fhir.validation.ValidationResult;
import io.codesmith.doc_to_fhir.dto.ValidationReport;
import org.hl7.fhir.common.hapi.validation.support.CommonCodeSystemsTerminologyService;
import org.hl7.fhir.common.hapi.validation.support.InMemoryTerminologyServerValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.common.hapi.validation.validator.FhirInstanceValidator;
import org.hl7.fhir.r4.model.Bundle;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Author: subramanyamadimulam
 * Date: 26/12/26
 */

@Service
public class FhirValidationService {

    private final FhirValidator validator;

    public FhirValidationService() {
        FhirContext ctx = FhirContext.forR4();
        ValidationSupportChain supportChain = new ValidationSupportChain(
                new DefaultProfileValidationSupport(ctx),
                new InMemoryTerminologyServerValidationSupport(ctx),
                new CommonCodeSystemsTerminologyService(ctx)
        );
        FhirInstanceValidator instanceValidator = new FhirInstanceValidator(supportChain);
        this.validator = ctx.newValidator().registerValidatorModule(instanceValidator);
    }

    public ValidationReport validate(Bundle bundle) {
        ValidationResult result = validator.validateWithResult(bundle);
        List<String> issues = result.getMessages().stream()
                .map(m -> "[%s] %s (%s)".formatted(m.getSeverity(), m.getMessage(), m.getLocationString()))
                .toList();
        return new ValidationReport(result.isSuccessful(), issues);
    }
}
