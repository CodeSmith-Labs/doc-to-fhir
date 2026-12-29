package io.codesmith.doc_to_fhir.repositories;

import io.codesmith.doc_to_fhir.domain.ExtractionPage;
import io.codesmith.doc_to_fhir.domain.PageStatus;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ExtractionPageRepository extends JpaRepository<ExtractionPage, UUID> {

    List<ExtractionPage> findByJobIdOrderByPageNumberAsc(UUID jobId);

    int countByJobIdAndStatus(UUID jobId, PageStatus status);
}
