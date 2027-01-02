package io.codesmith.doc_to_fhir.dto;

import org.springframework.core.io.Resource;
import org.springframework.util.MimeType;

public record ExtractionPageRequest(
        int pageNumber,
        int totalPages,
        String fileName,
        String headerContext,
        MimeType imageMimeType,
        Resource pageResource
) {}
