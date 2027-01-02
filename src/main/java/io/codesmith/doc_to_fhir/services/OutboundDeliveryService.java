package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.config.DeliveryProperties;
import io.codesmith.doc_to_fhir.domain.AuditEventType;
import io.codesmith.doc_to_fhir.domain.ExtractionJob;
import io.codesmith.doc_to_fhir.domain.TriageOutcome;
import io.codesmith.doc_to_fhir.repositories.ExtractionJobRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Optional outbound delivery triggered strictly when a job reaches AUTO_APPROVED or HUMAN_APPROVED.
 * Supports HMAC-SHA256-signed webhooks and direct HL7 FHIR R4 Bundle POSTs.
 */
@Service
@Slf4j
public class OutboundDeliveryService {

    private final DeliveryProperties properties;
    private final ExtractionJobRepository jobRepository;
    private final AuditService auditService;
    private final JsonMapper jsonMapper;
    private final HttpClient httpClient;

    @Autowired
    public OutboundDeliveryService(DeliveryProperties properties,
                                   ExtractionJobRepository jobRepository,
                                   AuditService auditService,
                                   JsonMapper jsonMapper) {
        this(properties, jobRepository, auditService, jsonMapper,
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(Math.max(1, properties.getTimeoutSeconds())))
                        .build());
    }

    OutboundDeliveryService(DeliveryProperties properties,
                            ExtractionJobRepository jobRepository,
                            AuditService auditService,
                            JsonMapper jsonMapper,
                            HttpClient httpClient) {
        this.properties = properties;
        this.jobRepository = jobRepository;
        this.auditService = auditService;
        this.jsonMapper = jsonMapper;
        this.httpClient = httpClient;
    }

    public void deliverIfApproved(ExtractionJob job) {
        if (job == null) {
            return;
        }
        TriageOutcome outcome = job.getTriageOutcome();
        if (outcome != TriageOutcome.AUTO_APPROVED && outcome != TriageOutcome.HUMAN_APPROVED) {
            return;
        }
        boolean webhookEnabled = notBlank(properties.getWebhookUrl());
        boolean fhirEnabled = notBlank(properties.getFhirServerUrl());
        if (!webhookEnabled && !fhirEnabled) {
            return;
        }

        boolean allSucceeded = true;
        if (webhookEnabled) {
            allSucceeded &= sendWebhook(job);
        }
        if (fhirEnabled) {
            allSucceeded &= pushToFhirServer(job);
        }

        job.setDeliveryStatus(allSucceeded ? "DELIVERED" : "FAILED");
        if (allSucceeded) {
            job.setDeliveredAt(OffsetDateTime.now());
        }
        jobRepository.save(job);
    }

    private boolean sendWebhook(ExtractionJob job) {
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("event", "extraction.approved");
            payload.put("jobId", job.getId().toString());
            payload.put("tenantId", job.getTenantId());
            payload.put("triageOutcome", job.getTriageOutcome().name());
            payload.put("documentSha256", job.getDocumentSha256() == null ? "" : job.getDocumentSha256().trim());
            payload.put("bundleUrl", "/api/v1/extractions/" + job.getId() + "/bundle");
            payload.put("timestamp", OffsetDateTime.now().toString());

            String body = jsonMapper.writeValueAsString(payload);
            HttpRequest.Builder req = HttpRequest.newBuilder()
                    .uri(URI.create(properties.getWebhookUrl().trim()))
                    .timeout(Duration.ofSeconds(Math.max(1, properties.getTimeoutSeconds())))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));

            if (notBlank(properties.getWebhookSecret())) {
                req.header("X-VaultIntake-Signature", "sha256=" + hmacSha256Hex(properties.getWebhookSecret(), body));
            }

            HttpResponse<String> response = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            boolean ok = response.statusCode() >= 200 && response.statusCode() < 300;
            auditService.record(job.getId(), job.getTenantId(),
                    ok ? AuditEventType.DELIVERY_SUCCEEDED : AuditEventType.DELIVERY_FAILED,
                    null, Map.of("target", "webhook", "httpStatus", response.statusCode()));
            log.info("Outbound webhook delivery jobId={} tenantId={} status={} ok={}",
                    job.getId(), job.getTenantId(), response.statusCode(), ok);
            return ok;
        } catch (Exception ex) {
            auditService.record(job.getId(), job.getTenantId(), AuditEventType.DELIVERY_FAILED,
                    null, Map.of("target", "webhook", "error", ex.getClass().getSimpleName()));
            log.warn("Outbound webhook delivery failed jobId={} tenantId={} type={}",
                    job.getId(), job.getTenantId(), ex.getClass().getSimpleName());
            return false;
        }
    }

    private boolean pushToFhirServer(ExtractionJob job) {
        if (!notBlank(job.getFhirBundleJson())) {
            return false;
        }
        try {
            String base = properties.getFhirServerUrl().trim().replaceAll("/+$", "");
            HttpRequest.Builder req = HttpRequest.newBuilder()
                    .uri(URI.create(base))
                    .timeout(Duration.ofSeconds(Math.max(1, properties.getTimeoutSeconds())))
                    .header("Content-Type", "application/fhir+json")
                    .POST(HttpRequest.BodyPublishers.ofString(job.getFhirBundleJson(), StandardCharsets.UTF_8));

            if (notBlank(properties.getFhirBearerToken())) {
                req.header("Authorization", "Bearer " + properties.getFhirBearerToken().trim());
            }

            HttpResponse<String> response = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            boolean ok = response.statusCode() >= 200 && response.statusCode() < 300;
            auditService.record(job.getId(), job.getTenantId(),
                    ok ? AuditEventType.DELIVERY_SUCCEEDED : AuditEventType.DELIVERY_FAILED,
                    null, Map.of("target", "fhir_server", "httpStatus", response.statusCode()));
            log.info("Outbound FHIR push jobId={} tenantId={} status={} ok={}",
                    job.getId(), job.getTenantId(), response.statusCode(), ok);
            return ok;
        } catch (Exception ex) {
            auditService.record(job.getId(), job.getTenantId(), AuditEventType.DELIVERY_FAILED,
                    null, Map.of("target", "fhir_server", "error", ex.getClass().getSimpleName()));
            log.warn("Outbound FHIR push failed jobId={} tenantId={} type={}",
                    job.getId(), job.getTenantId(), ex.getClass().getSimpleName());
            return false;
        }
    }

    static String hmacSha256Hex(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to compute HMAC-SHA256 signature", ex);
        }
    }

    private boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }
}
