package io.codesmith.doc_to_fhir.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TenantContextResolverTest {

    private final TenantContextResolver resolver = new TenantContextResolver();

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void prefersSignedJwtTenantClaimOverHeader() {
        Jwt jwt = new Jwt("token", Instant.now(), Instant.now().plusSeconds(300),
                Map.of("alg", "none"), Map.of("sub", "user-1", "tenant_id", "acme-health"));
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));

        assertEquals("acme-health", resolver.resolveTenant("spoofed-tenant"));
    }

    @Test
    void rejectsJwtMissingTenantClaim() {
        Jwt jwt = new Jwt("token", Instant.now(), Instant.now().plusSeconds(300),
                Map.of("alg", "none"), Map.of("sub", "user-1"));
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));

        assertThrows(AccessDeniedException.class, () -> resolver.resolveTenant("tenant-a"));
    }

    @Test
    void fallsBackToValidatedHeaderWhenUnauthenticated() {
        assertEquals("tenant-a", resolver.resolveTenant("tenant-a"));
        assertEquals("default", resolver.resolveTenant(null));
        assertThrows(IllegalArgumentException.class, () -> resolver.resolveTenant("bad tenant!"));
    }

    @Test
    void resolvesReviewerFromJwtOverFallback() {
        Jwt jwt = new Jwt("token", Instant.now(), Instant.now().plusSeconds(300),
                Map.of("alg", "none"), Map.of("sub", "user-42", "preferred_username", "dr.nair"));
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));

        assertEquals("dr.nair", resolver.resolveReviewer("spoofed-reviewer"));
        SecurityContextHolder.clearContext();
        assertEquals("local-reviewer", resolver.resolveReviewer(null));
    }
}
