package io.codesmith.doc_to_fhir.observability;

import io.codesmith.doc_to_fhir.domain.JobStatus;
import io.codesmith.doc_to_fhir.domain.TriageOutcome;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Low-cardinality domain metrics for Prometheus & Grafana dashboards.
 * Never attach high-cardinality labels (jobId, filename, SHA-256) or PHI to meters.
 */
@Component
public class ExtractionMetrics {

    private final MeterRegistry registry;
    private final AtomicInteger activeJobs = new AtomicInteger(0);
    private final DistributionSummary confidenceSummary;
    private final Counter validationIssuesCounter;

    public ExtractionMetrics(MeterRegistry registry) {
        this.registry = registry;
        Gauge.builder("doc_to_fhir.jobs.active", activeJobs, value -> value.get())
                .description("Number of extraction jobs currently being processed")
                .register(registry);
        this.confidenceSummary = DistributionSummary.builder("doc_to_fhir.confidence")
                .description("Merged extraction confidence score distribution (0.0 - 1.0)")
                .minimumExpectedValue(0.01)
                .maximumExpectedValue(1.0)
                .register(registry);
        this.validationIssuesCounter = Counter.builder("doc_to_fhir.fhir.validation.issues")
                .description("Total FHIR R4 validation warnings/errors emitted")
                .register(registry);
    }

    public void recordJobSubmitted(String tenantId, boolean duplicate) {
        Counter.builder("doc_to_fhir.jobs.submitted")
                .description("Total PDF extraction job submissions")
                .tag("tenant", safeTag(tenantId))
                .tag("duplicate", String.valueOf(duplicate))
                .register(registry)
                .increment();
    }

    public void recordJobRetry(String tenantId) {
        Counter.builder("doc_to_fhir.jobs.retry")
                .description("Total job retry requests")
                .tag("tenant", safeTag(tenantId))
                .register(registry)
                .increment();
    }

    public void recordReviewDecision(String tenantId, TriageOutcome outcome) {
        String triageTag = outcome == null ? "UNKNOWN" : outcome.name();
        Counter.builder("doc_to_fhir.jobs.triage")
                .description("Total extraction jobs routed by triage outcome")
                .tag("outcome", triageTag)
                .register(registry)
                .increment();
        Counter.builder("doc_to_fhir.jobs.reviewed")
                .description("Total human-in-the-loop review decisions")
                .tag("tenant", safeTag(tenantId))
                .tag("outcome", triageTag)
                .register(registry)
                .increment();
    }

    public void jobStarted() {
        activeJobs.incrementAndGet();
    }

    public void jobFinished() {
        activeJobs.updateAndGet(v -> Math.max(0, v - 1));
    }

    public void recordJobCompleted(String tenantId, JobStatus status, TriageOutcome triage, Duration duration) {
        String statusTag = status == null ? "UNKNOWN" : status.name();
        String triageTag = triage == null ? "NONE" : triage.name();
        Counter.builder("doc_to_fhir.jobs.completed")
                .description("Total extraction jobs reaching a terminal state")
                .tag("tenant", safeTag(tenantId))
                .tag("status", statusTag)
                .tag("triage", triageTag)
                .register(registry)
                .increment();
        if (triage != null) {
            Counter.builder("doc_to_fhir.jobs.triage")
                    .description("Total extraction jobs routed by triage outcome")
                    .tag("outcome", triageTag)
                    .register(registry)
                    .increment();
        }
        if (duration != null && !duration.isNegative()) {
            Timer.builder("doc_to_fhir.job.duration")
                    .description("End-to-end processing duration per extraction job")
                    .tag("status", statusTag)
                    .tag("triage", triageTag)
                    .register(registry)
                    .record(duration);
        }
    }

    public void recordPageOutcome(String status, String model, long latencyMs) {
        Counter.builder("doc_to_fhir.pages.processed")
                .description("Total PDF pages processed by status and model")
                .tag("status", safeTag(status))
                .tag("model", safeTag(model))
                .register(registry)
                .increment();
        if (latencyMs >= 0) {
            Timer.builder("doc_to_fhir.page.latency")
                    .description("Latency to render and extract a single PDF page")
                    .tag("status", safeTag(status))
                    .register(registry)
                    .record(Duration.ofMillis(latencyMs));
        }
    }

    public void recordLlmLatency(String model, String provider, long latencyMs) {
        if (latencyMs < 0) return;
        Timer.builder("doc_to_fhir.llm.latency")
                .description("Vision LLM inference call latency")
                .tag("model", safeTag(model))
                .tag("provider", safeTag(provider))
                .register(registry)
                .record(Duration.ofMillis(latencyMs));
    }

    public void recordConfidence(double confidence) {
        confidenceSummary.record(Math.max(0.0, Math.min(1.0, confidence)));
    }

    public void recordFhirValidation(boolean valid, List<String> issues) {
        Counter.builder("doc_to_fhir.fhir.validation")
                .description("Total FHIR R4 Bundle validations executed")
                .tag("valid", String.valueOf(valid))
                .register(registry)
                .increment();
        if (issues == null || issues.isEmpty()) {
            return;
        }
        validationIssuesCounter.increment(issues.size());
        for (String issue : issues) {
            String severity = "WARNING";
            if (issue != null) {
                if (issue.startsWith("[FATAL]")) severity = "FATAL";
                else if (issue.startsWith("[ERROR]")) severity = "ERROR";
            }
            Counter.builder("doc_to_fhir.fhir.validation.errors")
                    .description("Total FHIR R4 validation findings by severity")
                    .tag("severity", severity)
                    .register(registry)
                    .increment();
        }
    }

    public void recordDlq(String scope) {
        Counter.builder("doc_to_fhir.dlq")
                .description("Total dead-letter queue routing events")
                .tag("scope", safeTag(scope))
                .register(registry)
                .increment();
    }

    private static String safeTag(String value) {
        return (value == null || value.isBlank()) ? "unknown" : value.trim();
    }
}
