package io.codesmith.doc_to_fhir.dto;

import io.codesmith.doc_to_fhir.domain.AuditEventType;

import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

public record AuditEventResponse(
        UUID id,
        AuditEventType eventType,
        Integer pageNumber,
        Map<String, Object> details,
        OffsetDateTime createdAt
) {}
