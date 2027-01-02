package io.codesmith.doc_to_fhir.services.llm;

import io.codesmith.doc_to_fhir.config.LlmProperties;
import io.codesmith.doc_to_fhir.dto.ExtractionPageRequest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * OpenAI-compatible cloud VLM adapter (enabled with {@code doc-to-fhir.llm.provider=cloud}).
 * Note: Ensure a BAA and zero-data-retention policy are in place before sending PHI to any cloud endpoint.
 */
@Service
@ConditionalOnProperty(name = "doc-to-fhir.llm.provider", havingValue = "cloud")
public class CloudVlmDocumentExtractionClient implements DocumentExtractionClient {

    private final LlmProperties.Cloud config;
    private final JsonMapper jsonMapper;
    private final HttpClient httpClient;

    public CloudVlmDocumentExtractionClient(LlmProperties properties, JsonMapper jsonMapper) {
        this.config = properties.getCloud();
        this.jsonMapper = jsonMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    @Override
    public String extractPage(ExtractionPageRequest request) {
        if (config.getBaseUrl() == null || config.getBaseUrl().isBlank()) {
            throw new IllegalStateException("doc-to-fhir.llm.cloud.base-url must be configured when provider=cloud");
        }
        try {
            byte[] bytes = request.pageResource().getContentAsByteArray();
            String dataUrl = "data:%s;base64,%s".formatted(
                    request.imageMimeType().toString(),
                    Base64.getEncoder().encodeToString(bytes)
            );
            String userText = "Extract clinical facts from page %d of %d (%s) as raw JSON only. %s"
                    .formatted(request.pageNumber(), request.totalPages(),
                            request.fileName() == null ? "document.pdf" : request.fileName(),
                            request.headerContext() == null ? "" : request.headerContext());

            Map<String, Object> body = Map.of(
                    "model", config.getModel(),
                    "temperature", 0.0,
                    "messages", List.of(
                            Map.of("role", "system", "content",
                                    "You are a clinical document extraction engine. Return raw JSON only following the doc-to-fhir extraction schema. Never invent codes or dates."),
                            Map.of("role", "user", "content", List.of(
                                    Map.of("type", "text", "text", userText),
                                    Map.of("type", "image_url", "image_url", Map.of("url", dataUrl))
                            ))
                    )
            );

            String endpoint = config.getBaseUrl().replaceAll("/+$", "") + "/v1/chat/completions";
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(config.getTimeoutSeconds()))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonMapper.writeValueAsString(body)));
            if (config.getApiKey() != null && !config.getApiKey().isBlank()) {
                req.header("Authorization", "Bearer " + config.getApiKey());
            }

            HttpResponse<String> response = httpClient.send(req.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new IllegalStateException("Cloud VLM returned HTTP " + response.statusCode());
            }
            JsonNode root = jsonMapper.readTree(response.body());
            return root.path("choices").path(0).path("message").path("content").asString("");
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Cloud VLM request interrupted", ex);
        } catch (Exception ex) {
            throw new IllegalStateException("Cloud VLM request failed: " + ex.getClass().getSimpleName(), ex);
        }
    }

    @Override
    public String modelName() {
        return config.getModel();
    }

    @Override
    public String providerName() {
        return "cloud";
    }
}
