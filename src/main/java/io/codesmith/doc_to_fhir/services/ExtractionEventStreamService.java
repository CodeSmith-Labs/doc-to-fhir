package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.domain.AuditEventType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Tenant-scoped Server-Sent Events (SSE) broadcaster for real-time UI updates.
 * Replaces aggressive DB polling while carrying strictly non-PHI event metadata.
 */
@Service
@Slf4j
public class ExtractionEventStreamService {

    private static final long SSE_TIMEOUT_MS = 30 * 60 * 1000L;
    private static final int MAX_SUBSCRIBERS_PER_TENANT = 200;

    private final ConcurrentHashMap<String, CopyOnWriteArrayList<SseEmitter>> subscribers = new ConcurrentHashMap<>();

    public SseEmitter subscribe(String tenantId) {
        CopyOnWriteArrayList<SseEmitter> tenantList =
                subscribers.computeIfAbsent(tenantId, k -> new CopyOnWriteArrayList<>());
        if (tenantList.size() >= MAX_SUBSCRIBERS_PER_TENANT) {
            throw new IllegalStateException("Too many active live-update streams for workspace.");
        }

        SseEmitter emitter = new SseEmitter(SSE_TIMEOUT_MS);
        Runnable cleanup = () -> {
            tenantList.remove(emitter);
            if (tenantList.isEmpty()) {
                subscribers.remove(tenantId, tenantList);
            }
        };
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());

        tenantList.add(emitter);
        try {
            emitter.send(SseEmitter.event()
                    .name("connected")
                    .data(Map.of("tenantId", tenantId, "timestamp", OffsetDateTime.now().toString())));
        } catch (IOException ex) {
            cleanup.run();
        }
        return emitter;
    }

    public void publish(String tenantId, UUID jobId, AuditEventType eventType, Integer pageNumber) {
        List<SseEmitter> tenantList = subscribers.get(tenantId);
        if (tenantList == null || tenantList.isEmpty()) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("jobId", jobId == null ? null : jobId.toString());
        payload.put("eventType", eventType.name());
        if (pageNumber != null) {
            payload.put("pageNumber", pageNumber);
        }
        payload.put("timestamp", OffsetDateTime.now().toString());

        for (SseEmitter emitter : tenantList) {
            try {
                emitter.send(SseEmitter.event()
                        .name("job-update")
                        .data(payload));
            } catch (Exception ex) {
                tenantList.remove(emitter);
                if (tenantList.isEmpty()) {
                    subscribers.remove(tenantId, tenantList);
                }
            }
        }
    }

    public int activeSubscriberCount(String tenantId) {
        List<SseEmitter> tenantList = subscribers.get(tenantId);
        return tenantList == null ? 0 : tenantList.size();
    }
}
