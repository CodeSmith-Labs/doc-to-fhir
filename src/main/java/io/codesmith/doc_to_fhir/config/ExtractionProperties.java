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
}
