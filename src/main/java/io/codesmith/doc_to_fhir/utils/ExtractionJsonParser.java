package io.codesmith.doc_to_fhir.utils;

import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

/**
 * Author: subramanyamadimulam
 * Date: 23/12/26
 */

@Component
public class ExtractionJsonParser {

    private final JsonMapper jsonMapper;

    public ExtractionJsonParser(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    public ClinicalExtractionResult parse(String rawJson, int pageNumber) {
        if (rawJson == null || rawJson.isBlank()) {
            return emptyWithWarning(pageNumber, "Model returned empty response");
        }

        String cleaned = stripCodeFences(rawJson.trim());

        try {
            return jsonMapper.readValue(cleaned, ClinicalExtractionResult.class);
        } catch (Exception ex) {
            // Fallback: return an empty result with a warning so Tier-2 retry or HITL catches it
            return emptyWithWarning(
                    pageNumber,
                    "Failed to parse JSON on page %d: %s".formatted(pageNumber, ex.getMessage())
            );
        }
    }

    private String stripCodeFences(String text) {
        if (text.startsWith("```")) {
            int firstNewline = text.indexOf('\n');
            if (firstNewline != -1) {
                text = text.substring(firstNewline + 1);
            }
            if (text.endsWith("```")) {
                text = text.substring(0, text.length() - 3);
            }
            return text.trim();
        }
        // Extract strictly between the outermost '{' and '}' if extra chatter slipped in
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start != -1 && end > start) {
            return text.substring(start, end + 1);
        }
        return text;
    }

    private ClinicalExtractionResult emptyWithWarning(int pageNumber, String warning) {
        return new ClinicalExtractionResult(
                "OTHER", null, 0.0, List.of(warning),
                null, null, List.of(), List.of(), List.of()
        );
    }
}
