package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.domain.AuditEventType;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class ExtractionEventStreamServiceTest {

    @Test
    void tracksSubscribersPerTenantAndIsolatesBroadcasts() {
        ExtractionEventStreamService service = new ExtractionEventStreamService();

        SseEmitter acmeEmitter = service.subscribe("acme-health");
        SseEmitter otherEmitter = service.subscribe("other-clinic");

        assertThat(acmeEmitter).isNotNull();
        assertThat(otherEmitter).isNotNull();
        assertThat(service.activeSubscriberCount("acme-health")).isEqualTo(1);
        assertThat(service.activeSubscriberCount("other-clinic")).isEqualTo(1);
        assertThat(service.activeSubscriberCount("missing")).isZero();

        assertThatCode(() -> service.publish("acme-health", UUID.randomUUID(), AuditEventType.PAGE_COMPLETED, 1))
                .doesNotThrowAnyException();

        assertThatCode(() -> service.publish("unknown-tenant", UUID.randomUUID(), AuditEventType.JOB_COMPLETED, null))
                .doesNotThrowAnyException();

        assertThat(service.activeSubscriberCount("other-clinic")).isEqualTo(1);
        acmeEmitter.complete();
        otherEmitter.complete();
    }
}
