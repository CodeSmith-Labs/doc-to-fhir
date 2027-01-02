package io.codesmith.doc_to_fhir.config;

import io.codesmith.doc_to_fhir.controllers.ExtractionV1Controller;
import io.codesmith.doc_to_fhir.controllers.GlobalExceptionHandler;
import io.codesmith.doc_to_fhir.domain.JobStatus;
import io.codesmith.doc_to_fhir.domain.TriageOutcome;
import io.codesmith.doc_to_fhir.dto.JobStatusResponse;
import io.codesmith.doc_to_fhir.services.ExtractionEventStreamService;
import io.codesmith.doc_to_fhir.services.ExtractionJobService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import org.springframework.security.core.authority.SimpleGrantedAuthority;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ExtractionV1Controller.class)
@Import({SecurityConfig.class, TenantContextResolver.class, GlobalExceptionHandler.class})
@TestPropertySource(properties = "doc-to-fhir.security.enabled=true")
class SecurityConfigTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private ExtractionJobService jobService;

    @MockitoBean
    private ExtractionEventStreamService eventStreamService;

    @MockitoBean
    private JwtDecoder jwtDecoder;

    @Test
    void rejectsUnauthenticatedApiRequests() throws Exception {
        mockMvc.perform(get("/api/v1/extractions/{id}", UUID.randomUUID()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsJwtMissingTenantClaim() throws Exception {
        mockMvc.perform(get("/api/v1/extractions/{id}", UUID.randomUUID())
                        .with(jwt()
                                .authorities(new SimpleGrantedAuthority("SCOPE_extractions:read"))
                                .jwt(j -> j.subject("user-1"))))
                .andExpect(status().isForbidden());
    }

    @Test
    void enforcesRbacBetweenIntakeAndReviewerScopes() throws Exception {
        UUID jobId = UUID.randomUUID();
        mockMvc.perform(post("/api/v1/extractions/{id}/review", jobId)
                        .contentType("application/json")
                        .content("{\"action\":\"APPROVE\"}")
                        .with(jwt()
                                .authorities(new SimpleGrantedAuthority("SCOPE_extractions:write"))
                                .jwt(j -> j.subject("intake-1").claim("tenant_id", "acme-health"))))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/extractions/{id}/events", jobId)
                        .with(jwt()
                                .authorities(new SimpleGrantedAuthority("SCOPE_extractions:read"))
                                .jwt(j -> j.subject("reader-1").claim("tenant_id", "acme-health"))))
                .andExpect(status().isForbidden());

        when(jobService.getEvents("acme-health", jobId)).thenReturn(List.of());
        mockMvc.perform(get("/api/v1/extractions/{id}/events", jobId)
                        .with(jwt()
                                .authorities(new SimpleGrantedAuthority("SCOPE_extractions:review"))
                                .jwt(j -> j.subject("dr-1").claim("tenant_id", "acme-health"))))
                .andExpect(status().isOk());
    }

    @Test
    void usesSignedJwtTenantClaimAndIgnoresSpoofedHeader() throws Exception {
        UUID jobId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now();
        when(jobService.getStatus("acme-health", jobId)).thenReturn(new JobStatusResponse(
                jobId, "acme-health", "lab.pdf", JobStatus.COMPLETED,
                1, 1, TriageOutcome.AUTO_APPROVED, 0.96,
                List.of(), List.of(), null, null, 0, now, now));

        mockMvc.perform(get("/api/v1/extractions/{id}", jobId)
                        .header("X-Tenant-Id", "spoofed-tenant")
                        .with(jwt()
                                .authorities(new SimpleGrantedAuthority("SCOPE_extractions:read"))
                                .jwt(j -> j.subject("user-1").claim("tenant_id", "acme-health"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value("acme-health"));

        verify(jobService).getStatus("acme-health", jobId);
    }

    @Test
    void enforcesAuthOnSseStreamEndpoint() throws Exception {
        mockMvc.perform(get("/api/v1/extractions/stream"))
                .andExpect(status().isUnauthorized());

        org.springframework.web.servlet.mvc.method.annotation.SseEmitter emitter =
                new org.springframework.web.servlet.mvc.method.annotation.SseEmitter(1_000L);
        emitter.complete();
        when(eventStreamService.subscribe("acme-health")).thenReturn(emitter);

        mockMvc.perform(get("/api/v1/extractions/stream")
                        .with(jwt()
                                .authorities(new SimpleGrantedAuthority("SCOPE_extractions:read"))
                                .jwt(j -> j.subject("user-1").claim("tenant_id", "acme-health"))))
                .andExpect(status().isOk());

        verify(eventStreamService).subscribe("acme-health");
    }
}
