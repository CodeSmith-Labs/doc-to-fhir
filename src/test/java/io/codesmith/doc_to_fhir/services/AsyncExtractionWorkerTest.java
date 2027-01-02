package io.codesmith.doc_to_fhir.services;

import ca.uhn.fhir.context.FhirContext;
import io.codesmith.doc_to_fhir.config.ExtractionProperties;
import io.codesmith.doc_to_fhir.domain.*;
import io.codesmith.doc_to_fhir.observability.ExtractionMetrics;
import io.codesmith.doc_to_fhir.repositories.ExtractionJobRepository;
import io.codesmith.doc_to_fhir.repositories.ExtractionPageRepository;
import io.codesmith.doc_to_fhir.services.llm.DocumentExtractionClient;
import io.codesmith.doc_to_fhir.services.storage.BlobStorageService;
import io.codesmith.doc_to_fhir.utils.ExtractionJsonParser;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AsyncExtractionWorkerTest {

    @Test
    void routesCorruptPoisonPillPdfToTerminalFailedDlq() throws Exception {
        ExtractionJobRepository jobRepo = mock(ExtractionJobRepository.class);
        ExtractionPageRepository pageRepo = mock(ExtractionPageRepository.class);
        BlobStorageService blobStorage = mock(BlobStorageService.class);
        DocumentExtractionClient client = mock(DocumentExtractionClient.class);
        when(client.modelName()).thenReturn("medgemma2:e4b-nvfp4");
        when(client.providerName()).thenReturn("ollama");
        AuditService auditService = mock(AuditService.class);
        DeadLetterPublisher dlqPublisher = mock(DeadLetterPublisher.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        JsonMapper mapper = JsonMapper.builder().build();
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

        when(tx.execute(any())).thenAnswer(inv -> {
            TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(mock(TransactionStatus.class));
        });
        doAnswer(inv -> {
            Consumer<TransactionStatus> cb = inv.getArgument(0);
            cb.accept(mock(TransactionStatus.class));
            return null;
        }).when(tx).executeWithoutResult(any());

        UUID jobId = UUID.randomUUID();
        ExtractionJob job = new ExtractionJob();
        job.setId(jobId);
        job.setTenantId("tenant-x");
        job.setFilename("corrupt.pdf");
        job.setRawPdfObjectKey("tenants/tenant-x/jobs/" + jobId + "/source/corrupt.pdf");
        job.setStatus(JobStatus.PENDING);

        when(jobRepo.claimJobWithLease(eq(jobId), anyString(), any())).thenReturn(1);
        when(jobRepo.findById(jobId)).thenReturn(Optional.of(job));
        doAnswer(inv -> {
            Path dest = inv.getArgument(1);
            Files.writeString(dest, "definitely not a valid pdf", StandardCharsets.UTF_8);
            return null;
        }).when(blobStorage).downloadToFile(eq(job.getRawPdfObjectKey()), any(Path.class));

        AsyncExtractionWorker worker = new AsyncExtractionWorker(
                jobRepo,
                pageRepo,
                blobStorage,
                client,
                new ExtractionJsonParser(mapper),
                new ClinicalSanityValidator(),
                new ClinicalMapperService(),
                new FhirValidationService(FhirContext.forR4()),
                new TriageService(new ExtractionProperties()),
                FhirContext.forR4(),
                auditService,
                dlqPublisher,
                new ExtractionProperties(),
                mock(ExtractionMetrics.class),
                mock(OutboundDeliveryService.class),
                tx,
                mapper,
                executor
        );

        try {
            worker.processJob(jobId);
        } finally {
            executor.close();
        }

        assertEquals(JobStatus.FAILED, job.getStatus());
        assertEquals(TriageOutcome.FAILED_DLQ, job.getTriageOutcome());
        assertNotNull(job.getDlqReason());
        verify(dlqPublisher).publish(eq(jobId), eq("tenant-x"), isNull(), contains("PDF"));
        verify(client, never()).extractPage(any());
    }
}
