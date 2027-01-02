package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.domain.AuditEvent;
import io.codesmith.doc_to_fhir.domain.AuditEventType;
import io.codesmith.doc_to_fhir.repositories.AuditEventRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.UUID;

@Service
@Slf4j
public class AuditService {

    private final AuditEventRepository auditEventRepository;
    private final JsonMapper jsonMapper;
    private final ExtractionEventStreamService eventStreamService;

    @Autowired
    public AuditService(AuditEventRepository auditEventRepository,
                        JsonMapper jsonMapper,
                        ExtractionEventStreamService eventStreamService) {
        this.auditEventRepository = auditEventRepository;
        this.jsonMapper = jsonMapper;
        this.eventStreamService = eventStreamService;
    }

    AuditService(AuditEventRepository auditEventRepository, JsonMapper jsonMapper) {
        this(auditEventRepository, jsonMapper, null);
    }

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

        if (eventStreamService != null) {
            Runnable notify = () -> eventStreamService.publish(tenantId, jobId, eventType, pageNumber);
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        notify.run();
                    }
                });
            } else {
                notify.run();
            }
        }
    }
}
