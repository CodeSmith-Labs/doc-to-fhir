package io.codesmith.doc_to_fhir.dto;

import java.util.List;

/**
 * Author: subramanyamadimulam
 * Date: 26/12/26
 */

public record ValidationReport(boolean valid, List<String> issues) {}
