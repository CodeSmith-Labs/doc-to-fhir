package io.codesmith.doc_to_fhir.config;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * Resolves the authoritative tenant identifier.
 * When authenticated via OAuth2 JWT, always trusts the signed {@code tenant_id} (or {@code tid}) claim
 * over client-supplied headers to prevent cross-tenant spoofing.
 */
@Component
public class TenantContextResolver {

    private static final String DEFAULT_TENANT = "default";

    public String resolveTenant(String tenantHeader) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof Jwt jwt) {
            String claim = firstNonBlank(jwt.getClaimAsString("tenant_id"), jwt.getClaimAsString("tid"));
            if (claim == null) {
                throw new AccessDeniedException("JWT is missing required tenant_id claim.");
            }
            return validateTenant(claim);
        }
        if (tenantHeader == null || tenantHeader.isBlank()) {
            return DEFAULT_TENANT;
        }
        return validateTenant(tenantHeader.trim());
    }

    public String resolveReviewer(String fallbackReviewer) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof Jwt jwt) {
            String sub = firstNonBlank(jwt.getClaimAsString("preferred_username"), jwt.getSubject());
            if (sub != null) {
                return sub.length() > 128 ? sub.substring(0, 128) : sub;
            }
        }
        if (fallbackReviewer != null && !fallbackReviewer.isBlank()) {
            String trimmed = fallbackReviewer.trim();
            return trimmed.length() > 128 ? trimmed.substring(0, 128) : trimmed;
        }
        return "local-reviewer";
    }

    private String validateTenant(String tenant) {
        if (tenant.length() > 64 || !tenant.matches("[A-Za-z0-9._-]+")) {
            throw new IllegalArgumentException("Invalid tenant identifier.");
        }
        return tenant;
    }

    private String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a.trim();
        if (b != null && !b.isBlank()) return b.trim();
        return null;
    }
}
