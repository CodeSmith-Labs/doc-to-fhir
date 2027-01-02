package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.config.DeliveryProperties;
import io.codesmith.doc_to_fhir.domain.AuditEventType;
import io.codesmith.doc_to_fhir.domain.ExtractionJob;
import io.codesmith.doc_to_fhir.domain.TriageOutcome;
import io.codesmith.doc_to_fhir.repositories.ExtractionJobRepository;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class OutboundDeliveryServiceTest {

    @SuppressWarnings("unchecked")
    @Test
    void deliversSignedWebhookAndFhirBundleOnlyWhenApproved() throws Exception {
        DeliveryProperties props = new DeliveryProperties();
        props.setWebhookUrl("https://hooks.example.org/vaultintake");
        props.setWebhookSecret("super-secret");
        props.setFhirServerUrl("https://fhir.example.org/r4");
        props.setFhirBearerToken("tok-123");

        ExtractionJobRepository jobRepo = mock(ExtractionJobRepository.class);
        AuditService auditService = mock(AuditService.class);
        HttpClient httpClient = mock(HttpClient.class);
        HttpResponse<String> okResp = mock(HttpResponse.class);
        when(okResp.statusCode()).thenReturn(200);
        when(httpClient.send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class))).thenReturn(okResp);

        OutboundDeliveryService service = new OutboundDeliveryService(
                props, jobRepo, auditService, JsonMapper.builder().build(), httpClient);

        ExtractionJob reviewJob = new ExtractionJob();
        reviewJob.setId(UUID.randomUUID());
        reviewJob.setTenantId("t1");
        reviewJob.setTriageOutcome(TriageOutcome.NEEDS_REVIEW);
        service.deliverIfApproved(reviewJob);
        verifyNoInteractions(httpClient);

        ExtractionJob approved = new ExtractionJob();
        approved.setId(UUID.randomUUID());
        approved.setTenantId("t1");
        approved.setDocumentSha256("abc123");
        approved.setTriageOutcome(TriageOutcome.HUMAN_APPROVED);
        approved.setFhirBundleJson("{\"resourceType\":\"Bundle\"}");

        service.deliverIfApproved(approved);

        assertEquals("DELIVERED", approved.getDeliveryStatus());
        assertNotNull(approved.getDeliveredAt());
        verify(httpClient, times(2)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
        verify(auditService, times(2)).record(eq(approved.getId()), eq("t1"), eq(AuditEventType.DELIVERY_SUCCEEDED), isNull(), anyMap());

        String sig = OutboundDeliveryService.hmacSha256Hex("super-secret", "payload");
        assertEquals(64, sig.length());
    }
}
