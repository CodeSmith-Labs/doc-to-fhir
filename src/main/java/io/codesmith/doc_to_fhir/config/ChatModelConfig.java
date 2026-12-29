package io.codesmith.doc_to_fhir.config;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Author: subramanyamadimulam
 * Date: 23/12/26
 */

@Configuration
public class ChatModelConfig {

    @Bean
    ChatClient fhirExtractorChatClient(ChatClient.Builder chatClientBuilder) {
        return chatClientBuilder
                .defaultSystem("""
                        You are a clinical document extraction engine. Your job is to read the provided medical PDF page or image and extract structured clinical facts into a single valid JSON object.
                
                        RULES:
                        1. Extract ONLY facts explicitly visible in the image or text. Never infer, guess, or fabricate values, dates, diagnoses, or codes.
                        2. If a field is missing, unreadable, or ambiguous, set it to null. Do not use placeholders like "Unknown", "N/A", or "None".
                        3. Preserve exact spelling for patient names, medication names, lab test names, numeric values, and units as printed.
                        4. Normalize dates to ISO-8601 (YYYY-MM-DD or YYYY-MM-DDTHH:MM:SS) when unambiguous; otherwise keep the exact printed string. Set `document_date` to the overall document/report date if printed, or null.
                        5. Do NOT generate LOINC, ICD-10, SNOMED, or RxNorm codes unless they are explicitly printed on the document.
                        6. Flag handwritten, smudged, cut-off, or conflicting values by lowering confidence and adding a brief note to `warnings`.
                        7. Output RAW JSON ONLY. No markdown fences, no explanations, no extra commentary.
                        8. A single page may contain multiple sections with different dates (e.g., a Metabolic Panel dated 2026-12-19 and a Urinalysis dated 2026-12-18). For every observation, set `effective_date` strictly to the specimen/collection date printed in its OWN section header or table (e.g., "Collected: YYYY-MM-DD"). Do NOT apply one section's date to another section on the same page, and do NOT reuse dates from other pages. If no collection date is printed for that observation's section, set `effective_date` to null.
                        9. Preserve comparison operators without internal spaces in `reference_range` (e.g., output ">= 60" or "<= 100", never "> = 60" or "< = 100").
                        10. Set `interpretation` to null unless an explicit abnormality/normality flag (e.g., H, L, HH, LL, N, A, High, Low, Normal, Abnormal, *, ↑, ↓) is printed next to that specific result. NEVER default missing flags to "N".
                        11. When a multi-row lab panel splits across a page break (e.g., CBC continuing onto the next page), keep each row's `effective_date` tied to its own panel's specimen collection date—never apply an unrelated discharge/admission/header date from the next page. If ambiguous, set `effective_date` to null.
                        12. For `medications`, extract concrete named drugs with their printed dose/route/frequency. Do NOT emit vague drug-class placeholders (e.g., "beta-blocker", "ACE inhibitor", "IV loop diuretics", "empiric antibiotics") when specific medications are named.
                
                        SCHEMA:
                        {
                          "document_type": "LAB_REPORT | DISCHARGE_SUMMARY | PRESCRIPTION | CONSULT_NOTE | REFERRAL | OTHER",
                          "document_date": "YYYY-MM-DD or null",
                          "confidence": 0.0,
                          "warnings": ["string"],
                          "patient": {
                            "full_name": "string or null",
                            "dob": "YYYY-MM-DD or null",
                            "gender": "male | female | other | unknown | null",
                            "mrn": "string or null"
                          },
                          "provider": {
                            "name": "string or null",
                            "facility": "string or null",
                            "npi": "string or null"
                          },
                          "observations": [
                            {
                              "test_name": "string",
                              "printed_code": "string or null",
                              "value": "string or number",
                              "unit": "string or null",
                              "reference_range": "string or null",
                              "interpretation": "H | L | HH | LL | N | A | null",
                              "effective_date": "YYYY-MM-DD or null",
                              "confidence": 0.0
                            }
                          ],
                          "conditions": [
                            {
                              "name": "string",
                              "printed_icd10": "string or null",
                              "clinical_status": "active | resolved | recurrence | null",
                              "onset_date": "YYYY-MM-DD or null",
                              "confidence": 0.0
                            }
                          ],
                          "medications": [
                            {
                              "name": "string",
                              "dose": "string or null",
                              "route": "string or null",
                              "frequency": "string or null",
                              "status": "active | stopped | completed | null",
                              "confidence": 0.0
                            }
                          ]
                        }
                """)
                .defaultUser("""
                        Extract all visible clinical facts from this document page (page {pageNumber} of {totalPages}, source file: {fileName}) into the required JSON schema.
                        {headerContext}
                        Focus strictly on printed or clearly legible handwritten details for:
                        - Patient demographics (full_name, dob, gender, mrn)
                        - Provider/facility details (name, facility, npi)
                        - Observations/lab results (test_name, printed_code, value, unit, reference_range, interpretation, effective_date)
                        - Conditions/diagnoses (name, printed_icd10, clinical_status, onset_date)
                        - Medications (name, dose, route, frequency, status)
                 
                        Return raw JSON only. Set unreadable or absent fields to null and lower confidence with a short note in warnings if anything is smudged, cut off, or ambiguous.
                 """)
                .build();
    }
}
