package io.codesmith.doc_to_fhir.services;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.context.support.ConceptValidationOptions;
import ca.uhn.fhir.context.support.DefaultProfileValidationSupport;
import ca.uhn.fhir.context.support.IValidationSupport;
import ca.uhn.fhir.context.support.LookupCodeRequest;
import ca.uhn.fhir.context.support.ValidateCodeRequest;
import ca.uhn.fhir.context.support.ValidationSupportContext;
import ca.uhn.fhir.util.UrlUtil;
import ca.uhn.fhir.validation.FhirValidator;
import ca.uhn.fhir.validation.ResultSeverityEnum;
import ca.uhn.fhir.validation.ValidationResult;
import io.codesmith.doc_to_fhir.dto.ValidationReport;
import org.hl7.fhir.common.hapi.validation.support.BaseValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.CommonCodeSystemsTerminologyService;
import org.hl7.fhir.common.hapi.validation.support.InMemoryTerminologyServerValidationSupport;
import org.hl7.fhir.common.hapi.validation.support.ValidationSupportChain;
import org.hl7.fhir.common.hapi.validation.validator.FhirInstanceValidator;
import org.hl7.fhir.instance.model.api.IBaseResource;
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
        // Large external code systems (LOINC, ICD-10-CM, RxNorm) are not bundled offline;
        // accept only those known canonical URIs as informational so typos still warn.
        IValidationSupport externalSystemSupport = new OfflineExternalCodeSystemSupport(ctx);

        ValidationSupportChain supportChain = new ValidationSupportChain(
                new DefaultProfileValidationSupport(ctx),
                new InMemoryTerminologyServerValidationSupport(ctx),
                new CommonCodeSystemsTerminologyService(ctx),
                externalSystemSupport
        );
        FhirInstanceValidator instanceValidator = new FhirInstanceValidator(supportChain);
        this.validator = ctx.newValidator()
                .setValidateAgainstStandardSchema(false)
                .setValidateAgainstStandardSchematron(false)
                .registerValidatorModule(instanceValidator);
    }

    private static final class OfflineExternalCodeSystemSupport extends BaseValidationSupport {

        private OfflineExternalCodeSystemSupport(FhirContext ctx) {
            super(ctx);
        }

        @Override
        public String getName() {
            return getFhirContext().getVersion().getVersion() + " Offline External CodeSystem Support";
        }

        @Override
        public boolean isValueSetSupported(ValidationSupportContext context, String theValueSetUrl) {
            return true;
        }

        @Override
        public boolean isCodeSystemSupported(ValidationSupportContext context, String theSystem) {
            if (theSystem == null) {
                return false;
            }
            String canonicalUrl = UrlUtil.parseCanonicalUrl(theSystem).url();
            return OFFLINE_EXTERNAL_CODE_SYSTEMS.contains(canonicalUrl);
        }

        @Override
        public LookupCodeResult lookupCode(ValidationSupportContext context, LookupCodeRequest request) {
            if (isCodeSystemSupported(context, request.getSystem())) {
                return new LookupCodeResult().setFound(true);
            }
            return null;
        }

        @Override
        public CodeValidationResult validateCode(
                ValidationSupportContext context,
                ConceptValidationOptions options,
                ValidateCodeRequest request) {
            if (!isCodeSystemSupported(context, request.getCodeSystem())) {
                return null;
            }
            return new CodeValidationResult().setCode(request.getCode());
        }

        @Override
        public CodeValidationResult validateCodeInValueSet(
                ValidationSupportContext context,
                ConceptValidationOptions options,
                String theCodeSystem,
                String theCode,
                String theDisplay,
                IBaseResource theValueSet) {
            if (!isCodeSystemSupported(context, theCodeSystem)) {
                return null;
            }
            return new CodeValidationResult()
                    .setCode(theCode)
                    .setSeverity(IssueSeverity.INFORMATION)
                    .setMessage("Code " + theCodeSystem + "#" + theCode
                            + " was not checked because the CodeSystem is not available");
        }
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
