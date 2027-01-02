package io.codesmith.doc_to_fhir.services.llm;

import io.codesmith.doc_to_fhir.dto.ExtractionPageRequest;

/**
 * Provider-agnostic vision LLM extraction contract.
 * Swap between on-prem Ollama (MedGemma) and cloud VLMs via {@code doc-to-fhir.llm.provider}.
 */
public interface DocumentExtractionClient {

    String extractPage(ExtractionPageRequest request);

    String modelName();

    String providerName();
}
