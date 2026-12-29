package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.domain.AuditEvent;
import io.codesmith.doc_to_fhir.domain.AuditEventType;
import io.codesmith.doc_to_fhir.repositories.AuditEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class AuditService {

    private final AuditEventRepository auditEventRepository;
    private final JsonMapper jsonMapper;

    @Transactional
    public void record(UUID jobId, String tenantId, AuditEventType eventType, Integer pageNumber, Map<String, ?> details) {
        AuditEvent event = new AuditEvent();
        event.setJobId(jobId);
        event.setTenantId(tenantId);
        event.setEventType(eventType);
        event.setPageNumber(pageNumber);
        if (details != null && !details.isEmpty()) {
            try {
                event.setDetailsJson(jsonMapper.writeValueAsString(details));
            } catch (Exception ex) {
                log.warn("Failed to serialize audit details for {}: {}", eventType, ex.getMessage());
            }
        }
        auditEventRepository.save(event);
    }
}
