package io.codesmith.doc_to_fhir.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Optional outbound delivery configuration fired strictly on AUTO_APPROVED or HUMAN_APPROVED jobs.
 */
@ConfigurationProperties(prefix = "doc-to-fhir.delivery")
@Getter
@Setter
public class DeliveryProperties {
    /** Optional HTTP endpoint receiving an HMAC-SHA256-signed approval notification payload. */
    private String webhookUrl = "";
    /** Shared secret used to compute X-VaultIntake-Signature (sha256=hex) on webhook deliveries. */
    private String webhookSecret = "";
    /** Optional external HL7 FHIR R4 server base URL (e.g. https://fhir.example.org/r4). */
    private String fhirServerUrl = "";
    /** Optional bearer token for outbound FHIR server POST requests. */
    private String fhirBearerToken = "";
    /** HTTP timeout in seconds for outbound webhook and FHIR delivery calls. */
    private int timeoutSeconds = 15;
}
