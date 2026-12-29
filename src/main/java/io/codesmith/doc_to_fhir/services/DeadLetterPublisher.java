package io.codesmith.doc_to_fhir.services;

import java.util.UUID;

public interface DeadLetterPublisher {
    void publish(UUID jobId, String tenantId, Integer pageNumber, String reason);
}
