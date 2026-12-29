package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.domain.AuditEventType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuditDeadLetterPublisher implements DeadLetterPublisher {

    private final AuditService auditService;

    @Override
    public void publish(UUID jobId, String tenantId, Integer pageNumber, String reason) {
        log.error("DLQ routed jobId={} tenantId={} page={} reason={}", jobId, tenantId, pageNumber, reason);
        AuditEventType type = pageNumber == null ? AuditEventType.JOB_DLQ : AuditEventType.PAGE_DLQ;
        auditService.record(jobId, tenantId, type, pageNumber, Map.of("reason", reason == null ? "unknown" : reason));
    }
}
