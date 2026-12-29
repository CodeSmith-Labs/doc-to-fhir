package io.codesmith.doc_to_fhir.services;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class AsyncExtractionDispatcher {

    private final AsyncExtractionWorker worker;

    @Async("extractionAsyncExecutor")
    public void dispatch(UUID jobId) {
        try {
            worker.processJob(jobId);
        } catch (Exception ex) {
            log.error("Unexpected failure in async extraction worker for jobId={}", jobId, ex);
        }
    }
}
