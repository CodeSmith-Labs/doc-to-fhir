package io.codesmith.doc_to_fhir.controllers;

import io.codesmith.doc_to_fhir.services.ExtractionService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Author: subramanyamadimulam
 * Date: 23/12/26
 */

@RestController
@RequestMapping("/api/extractors/")
@RequiredArgsConstructor
public class ExtractionController {

    private final ExtractionService extractionService;

    @PostMapping(value = "/r4")
    ResponseEntity<?> extractR4(MultipartFile file) throws  Exception {
        return extractionService.extractDocument(file.getResource());
    }
}
