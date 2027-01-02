package io.codesmith.doc_to_fhir.services;

import io.codesmith.doc_to_fhir.config.ExtractionProperties;
import io.codesmith.doc_to_fhir.domain.AuditEventType;
import io.codesmith.doc_to_fhir.domain.ExtractionJob;
import io.codesmith.doc_to_fhir.domain.JobStatus;
import io.codesmith.doc_to_fhir.repositories.ExtractionJobRepository;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AsyncExtractionDispatcherTest {

    @Test
    void processesJobsStrictlyFifoWithMaxConcurrentJobsOne() throws Exception {
        AsyncExtractionWorker worker = mock(AsyncExtractionWorker.class);
        ExtractionProperties props = new ExtractionProperties();
        props.setMaxConcurrentJobs(1);

        List<UUID> order = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger inFlight = new AtomicInteger(0);
        AtomicInteger maxInFlight = new AtomicInteger(0);
        CountDownLatch done = new CountDownLatch(3);

        doAnswer(inv -> {
            UUID id = inv.getArgument(0);
            int cur = inFlight.incrementAndGet();
            maxInFlight.accumulateAndGet(cur, Math::max);
            order.add(id);
            Thread.sleep(40);
            inFlight.decrementAndGet();
            done.countDown();
            return null;
        }).when(worker).processJob(any(UUID.class));

        AsyncExtractionDispatcher dispatcher = new AsyncExtractionDispatcher(worker, props);
        dispatcher.startConsumers();
        try {
            UUID j1 = UUID.randomUUID();
            UUID j2 = UUID.randomUUID();
            UUID j3 = UUID.randomUUID();
            dispatcher.dispatch(j1);
            dispatcher.dispatch(j2);
            dispatcher.dispatch(j3);

            assertTrue(done.await(5, TimeUnit.SECONDS), "All queued jobs should finish");
            assertEquals(1, maxInFlight.get(), "Only one job may execute at a time");
            assertEquals(List.of(j1, j2, j3), order, "Jobs must execute strictly FIFO");
            assertEquals(0, dispatcher.queueDepth());
        } finally {
            dispatcher.stopConsumers();
        }
    }

    @Test
    void recoversStaleProcessingLeasesAndRequeuesPendingJobs() {
        AsyncExtractionWorker worker = mock(AsyncExtractionWorker.class);
        ExtractionProperties props = new ExtractionProperties();
        props.setLeaseTimeoutSeconds(120);
        ExtractionJobRepository jobRepo = mock(ExtractionJobRepository.class);
        AuditService auditService = mock(AuditService.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(inv -> {
            TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(mock(TransactionStatus.class));
        });

        ExtractionJob stale = new ExtractionJob();
        stale.setId(UUID.randomUUID());
        stale.setTenantId("t1");
        stale.setStatus(JobStatus.PROCESSING);
        stale.setLockedBy("pod-crashed-1");

        UUID orphanedPending = UUID.randomUUID();
        when(jobRepo.findStaleProcessingJobs(any())).thenReturn(List.of(stale));
        when(jobRepo.findPendingJobIds()).thenReturn(List.of(stale.getId(), orphanedPending));

        AsyncExtractionDispatcher dispatcher = new AsyncExtractionDispatcher(worker, props, jobRepo, auditService, tx);
        int recovered = dispatcher.recoverStaleAndPendingJobs();

        assertEquals(1, recovered);
        assertEquals(JobStatus.PENDING, stale.getStatus());
        assertNull(stale.getLockedBy());
        assertNull(stale.getHeartbeatAt());
        assertEquals(2, dispatcher.queueDepth());
        verify(auditService).record(eq(stale.getId()), eq("t1"), eq(AuditEventType.JOB_LEASE_RECOVERED), isNull(), any());
    }
}
