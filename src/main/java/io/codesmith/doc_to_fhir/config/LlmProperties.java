package io.codesmith.doc_to_fhir.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "doc-to-fhir.llm")
@Getter
@Setter
public class LlmProperties {
    /** Supported values: ollama (local / on-prem PHI-safe) or cloud (OpenAI-compatible VLM endpoint). */
    private String provider = "ollama";
    private Cloud cloud = new Cloud();

    @Getter
    @Setter
    public static class Cloud {
        private String baseUrl = "";
        private String apiKey = "";
        private String model = "gpt-4o-mini";
        private int timeoutSeconds = 120;
    }
}
