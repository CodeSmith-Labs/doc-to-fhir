package io.codesmith.doc_to_fhir.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "doc-to-fhir.security")
@Getter
@Setter
public class SecurityProperties {
    /**
     * Enable OAuth2 JWT resource server security for API endpoints.
     * Defaults to false for local development; enabled in production via profile or SECURITY_ENABLED=true.
     */
    private boolean enabled = false;
}
