package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.config.ExtractionProperties;
import io.codesmith.doc_to_fhir.domain.AuditEventType;
import io.codesmith.doc_to_fhir.domain.ExtractionJob;
import io.codesmith.doc_to_fhir.domain.JobStatus;
import io.codesmith.doc_to_fhir.repositories.ExtractionJobRepository;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Bounded FIFO job dispatcher backed by PostgreSQL leases (FOR UPDATE SKIP LOCKED).
 * Excess uploads remain visibly in PENDING (Queued) state and survive restarts/crashes
 * via periodic stale-lease recovery and pending-job re-discovery.
 */
@Service
@Slf4j
public class AsyncExtractionDispatcher {

    private final AsyncExtractionWorker worker;
    private final ExtractionProperties extractionProperties;
    private final ExtractionJobRepository jobRepository;
    private final AuditService auditService;
    private final TransactionTemplate transactionTemplate;

    private final BlockingQueue<UUID> queue = new LinkedBlockingQueue<>();
    private final Set<UUID> enqueued = ConcurrentHashMap.newKeySet();
    private final List<Thread> backgroundThreads = new ArrayList<>();
    private volatile boolean running = true;

    @Autowired
    public AsyncExtractionDispatcher(AsyncExtractionWorker worker,
                                     ExtractionProperties extractionProperties,
                                     ExtractionJobRepository jobRepository,
                                     AuditService auditService,
                                     TransactionTemplate transactionTemplate) {
        this.worker = worker;
        this.extractionProperties = extractionProperties;
        this.jobRepository = jobRepository;
        this.auditService = auditService;
        this.transactionTemplate = transactionTemplate;
    }

    /** Lightweight constructor used by unit tests focusing on FIFO ordering. */
    AsyncExtractionDispatcher(AsyncExtractionWorker worker, ExtractionProperties extractionProperties) {
        this(worker, extractionProperties, null, null, null);
    }

    @PostConstruct
    void startConsumers() {
        int concurrency = Math.max(1, extractionProperties.getMaxConcurrentJobs());
        for (int i = 0; i < concurrency; i++) {
            int idx = i + 1;
            Thread t = Thread.ofVirtual()
                    .name("doc-job-worker-" + idx)
                    .start(this::consumeLoop);
            backgroundThreads.add(t);
        }
        if (jobRepository != null && transactionTemplate != null) {
            Thread sweeper = Thread.ofVirtual()
                    .name("doc-lease-sweeper")
                    .start(this::recoveryLoop);
            backgroundThreads.add(sweeper);
        }
        log.info("Started FIFO extraction job queue with maxConcurrentJobs={} leaseTimeoutSeconds={}",
                concurrency, extractionProperties.getLeaseTimeoutSeconds());
    }

    @PreDestroy
    void stopConsumers() {
        running = false;
        for (Thread thread : backgroundThreads) {
            if (thread != null) {
                thread.interrupt();
            }
        }
    }

    public void dispatch(UUID jobId) {
        if (jobId == null) {
            return;
        }
        if (enqueued.add(jobId)) {
            queue.offer(jobId);
            log.info("Enqueued extraction job jobId={} queueDepth={}", jobId, queue.size());
        }
    }

    public int queueDepth() {
        return queue.size();
    }

    /** Recovers stale PROCESSING jobs whose heartbeat expired and re-queues orphaned PENDING jobs. */
    int recoverStaleAndPendingJobs() {
        if (jobRepository == null || transactionTemplate == null) {
            return 0;
        }
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime cutoff = now.minusSeconds(Math.max(30, extractionProperties.getLeaseTimeoutSeconds()));

        List<ExtractionJob> recovered = transactionTemplate.execute(status -> {
            List<ExtractionJob> stale = jobRepository.findStaleProcessingJobs(cutoff);
            for (ExtractionJob job : stale) {
                String previousOwner = job.getLockedBy();
                job.setStatus(JobStatus.PENDING);
                job.setLockedBy(null);
                job.setHeartbeatAt(null);
                job.setUpdatedAt(now);
                jobRepository.save(job);
                if (auditService != null) {
                    auditService.record(job.getId(), job.getTenantId(), AuditEventType.JOB_LEASE_RECOVERED, null,
                            Map.of("previousWorker", previousOwner == null ? "unknown" : previousOwner));
                }
                log.warn("Recovered stale job lease jobId={} tenantId={} previousWorker={}",
                        job.getId(), job.getTenantId(), previousOwner);
            }
            return stale;
        });

        List<UUID> pendingIds = jobRepository.findPendingJobIds();
        for (UUID pendingId : pendingIds) {
            dispatch(pendingId);
        }
        return recovered == null ? 0 : recovered.size();
    }

    private void recoveryLoop() {
        long intervalMs = Math.max(5000L, extractionProperties.getRecoverySweepIntervalMs());
        while (running && !Thread.currentThread().isInterrupted()) {
            try {
                recoverStaleAndPendingJobs();
            } catch (Exception ex) {
                log.warn("Lease recovery sweep failed: {}", ex.getClass().getSimpleName());
            }
            try {
                Thread.sleep(intervalMs);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private void consumeLoop() {
        while (running && !Thread.currentThread().isInterrupted()) {
            UUID jobId;
            try {
                jobId = queue.take();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                break;
            }
            try {
                worker.processJob(jobId);
            } catch (Exception ex) {
                log.error("Unexpected failure in FIFO extraction worker for jobId={}", jobId, ex);
            } finally {
                enqueued.remove(jobId);
            }
        }
    }
}
