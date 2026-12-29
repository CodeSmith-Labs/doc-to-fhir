package io.codesmith.doc_to_fhir.services;

import io.github.resilience4j.bulkhead.annotation.Bulkhead;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.util.MimeType;

@Service
@RequiredArgsConstructor
public class OllamaVisionGateway {

    private final ChatClient fhirExtractorChatClient;

    @Retry(name = "ollamaVlm")
    @CircuitBreaker(name = "ollamaVlm")
    @Bulkhead(name = "ollamaVlm", type = Bulkhead.Type.SEMAPHORE)
    public String extractPage(int pageNumber,
                              int totalPages,
                              String fileName,
                              String headerContext,
                              MimeType imageMimeType,
                              Resource pageResource) {
        return fhirExtractorChatClient.prompt()
                .user(u -> u
                        .param("pageNumber", pageNumber)
                        .param("totalPages", totalPages)
                        .param("fileName", fileName == null ? "document.pdf" : fileName)
                        .param("headerContext", headerContext == null ? "" : headerContext)
                        .media(imageMimeType, pageResource))
                .call()
                .content();
    }
}
