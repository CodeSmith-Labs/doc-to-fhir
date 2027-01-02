package io.codesmith.doc_to_fhir.observability;

import io.codesmith.doc_to_fhir.domain.JobStatus;
import io.codesmith.doc_to_fhir.domain.TriageOutcome;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ExtractionMetricsTest {

    @Test
    void recordsDomainCountersGaugesTimersAndExactPhase4Metrics() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ExtractionMetrics metrics = new ExtractionMetrics(registry);

        metrics.recordJobSubmitted("tenant-a", false);
        metrics.recordJobSubmitted("tenant-a", true);
        metrics.recordJobRetry("tenant-a");
        metrics.jobStarted();
        assertEquals(1.0, registry.get("doc_to_fhir.jobs.active").gauge().value());

        metrics.recordLlmLatency("medgemma2:e4b-nvfp4", "ollama", 1200L);
        metrics.recordPageOutcome("completed", "medgemma2:e4b-nvfp4", 1250L);
        metrics.recordPageOutcome("deferred", "medgemma2:e4b-nvfp4", 50L);
        metrics.recordConfidence(0.92);
        metrics.recordFhirValidation(true, List.of());
        metrics.recordFhirValidation(false, List.of("[ERROR] bad ref (Bundle)", "[WARNING] check unit (Obs)", "[FATAL] broken (Bundle)"));
        metrics.recordDlq("page");
        metrics.recordJobCompleted("tenant-a", JobStatus.COMPLETED, TriageOutcome.AUTO_APPROVED, Duration.ofSeconds(4));
        metrics.jobFinished();

        assertEquals(0.0, registry.get("doc_to_fhir.jobs.active").gauge().value());
        assertEquals(1.0, registry.get("doc_to_fhir.jobs.submitted").tag("duplicate", "false").counter().count());
        assertEquals(1.0, registry.get("doc_to_fhir.jobs.submitted").tag("duplicate", "true").counter().count());
        assertEquals(1.0, registry.get("doc_to_fhir.jobs.retry").tag("tenant", "tenant-a").counter().count());
        assertEquals(1.0, registry.get("doc_to_fhir.jobs.triage").tag("outcome", "AUTO_APPROVED").counter().count());
        assertEquals(1, registry.get("doc_to_fhir.llm.latency").tag("model", "medgemma2:e4b-nvfp4").tag("provider", "ollama").timer().count());
        assertEquals(1.0, registry.get("doc_to_fhir.pages.processed").tag("status", "completed").tag("model", "medgemma2:e4b-nvfp4").counter().count());
        assertEquals(1.0, registry.get("doc_to_fhir.pages.processed").tag("status", "deferred").tag("model", "medgemma2:e4b-nvfp4").counter().count());
        assertEquals(1.0, registry.get("doc_to_fhir.fhir.validation.errors").tag("severity", "ERROR").counter().count());
        assertEquals(1.0, registry.get("doc_to_fhir.fhir.validation.errors").tag("severity", "WARNING").counter().count());
        assertEquals(1.0, registry.get("doc_to_fhir.fhir.validation.errors").tag("severity", "FATAL").counter().count());
        assertEquals(1.0, registry.get("doc_to_fhir.dlq").tag("scope", "page").counter().count());
        assertEquals(0.92, registry.get("doc_to_fhir.confidence").summary().mean(), 0.0001);
    }
}
