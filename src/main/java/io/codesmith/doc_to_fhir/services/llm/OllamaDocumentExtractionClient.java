package io.codesmith.doc_to_fhir.services.llm;

import io.codesmith.doc_to_fhir.dto.ExtractionPageRequest;
import io.codesmith.doc_to_fhir.services.OllamaVisionGateway;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "doc-to-fhir.llm.provider", havingValue = "ollama", matchIfMissing = true)
public class OllamaDocumentExtractionClient implements DocumentExtractionClient {

    private final OllamaVisionGateway gateway;
    private final String modelName;

    public OllamaDocumentExtractionClient(
            OllamaVisionGateway gateway,
            @Value("${spring.ai.ollama.chat.model:unknown}") String modelName) {
        this.gateway = gateway;
        this.modelName = modelName;
    }

    @Override
    public String extractPage(ExtractionPageRequest request) {
        return gateway.extractPage(
                request.pageNumber(),
                request.totalPages(),
                request.fileName(),
                request.headerContext(),
                request.imageMimeType(),
                request.pageResource()
        );
    }

    @Override
    public String modelName() {
        return modelName;
    }

    @Override
    public String providerName() {
        return "ollama";
    }
}
