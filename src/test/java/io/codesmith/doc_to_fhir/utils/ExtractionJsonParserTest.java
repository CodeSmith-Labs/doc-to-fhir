package io.codesmith.doc_to_fhir.utils;

import io.codesmith.doc_to_fhir.dto.ClinicalExtractionResult;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.*;

class ExtractionJsonParserTest {

    private final ExtractionJsonParser parser = new ExtractionJsonParser(JsonMapper.builder().build());

    @Test
    void parsesRawJson() {
        String json = """
                {
                  "document_type": "LAB_REPORT",
                  "document_date": "2026-12-20",
                  "confidence": 0.95,
                  "warnings": [],
                  "patient": {"full_name": "Jane Doe", "dob": "1985-04-12", "gender": "female", "mrn": "12345"},
                  "observations": [{"test_name": "Glucose", "value": 98, "unit": "mg/dL", "confidence": 0.99}]
                }
                """;
        ClinicalExtractionResult result = parser.parse(json, 1);
        assertEquals("LAB_REPORT", result.documentType());
        assertEquals("Jane Doe", result.patient().fullName());
        assertEquals(1, result.observations().size());
        assertEquals("98", result.observations().getFirst().valueAsText());
    }

    @Test
    void parsesFencedJsonWithSurroundingProse() {
        String raw = """
                Here is the extracted result:
                ```json
                {"document_type": "CONSULT_NOTE", "confidence": 0.8}
                ```
                Hope this helps!
                """;
        ClinicalExtractionResult result = parser.parse(raw, 2);
        assertEquals("CONSULT_NOTE", result.documentType());
        assertEquals(0.8, result.confidence());
        assertTrue(result.warnings().isEmpty());
    }

    @Test
    void returnsEmptyWithWarningOnBlankNullOrMalformed() {
        assertFalse(parser.parse("   ", 1).warnings().isEmpty());
        assertFalse(parser.parse("null", 1).warnings().isEmpty());
        ClinicalExtractionResult malformed = parser.parse("{not valid json", 3);
        assertEquals("OTHER", malformed.documentType());
        assertTrue(malformed.warnings().getFirst().contains("page 3"));
    }
}
