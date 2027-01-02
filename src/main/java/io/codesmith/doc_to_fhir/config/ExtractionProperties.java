package io.codesmith.doc_to_fhir.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "doc-to-fhir.extraction")
@Getter
@Setter
public class ExtractionProperties {
    private int maxPageRetries = 3;
    private double autoApproveConfidence = 0.85;
    private String promptVersion = "v1.0";
    /** Maximum number of PDF jobs actively processing at once; extras remain Queued (PENDING). */
    private int maxConcurrentJobs = 1;
    /** Maximum number of pages extracted concurrently within a single job. */
    private int maxConcurrentPagesPerJob = 1;
    /** Wait interval when the VLM circuit breaker is open/half-open or bulkhead is busy. */
    private long resilienceBackoffMs = 5000;
    /** Maximum consecutive resilience waits per page before marking the page failed for manual retry. */
    private int maxResilienceWaits = 12;
    /** Maximum allowed pages per uploaded PDF before routing to terminal FAILED_DLQ. */
    private int maxPagesPerDocument = 100;
    /** Seconds without a heartbeat before a PROCESSING job lease is considered stale and recovered. */
    private int leaseTimeoutSeconds = 300;
    /** Interval in seconds between worker heartbeats while processing a job. */
    private int heartbeatIntervalSeconds = 30;
    /** Interval in milliseconds for sweeping stale PROCESSING leases and orphaned PENDING jobs. */
    private long recoverySweepIntervalMs = 30000;
}
