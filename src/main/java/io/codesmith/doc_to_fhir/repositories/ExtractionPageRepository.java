package io.codesmith.doc_to_fhir.repositories;

import io.codesmith.doc_to_fhir.domain.ExtractionPage;
import io.codesmith.doc_to_fhir.domain.PageStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExtractionPageRepository extends JpaRepository<ExtractionPage, UUID> {

    List<ExtractionPage> findByJobIdOrderByPageNumberAsc(UUID jobId);

    @Query("""
            SELECT p FROM ExtractionPage p
              JOIN ExtractionJob j ON j.id = p.jobId
             WHERE p.jobId = :jobId
               AND j.tenantId = :tenantId
             ORDER BY p.pageNumber ASC
            """)
    List<ExtractionPage> findByJobIdAndTenantIdOrderByPageNumberAsc(@Param("jobId") UUID jobId,
                                                                    @Param("tenantId") String tenantId);

    @Query("""
            SELECT p FROM ExtractionPage p
              JOIN ExtractionJob j ON j.id = p.jobId
             WHERE p.jobId = :jobId
               AND p.pageNumber = :pageNumber
               AND j.tenantId = :tenantId
            """)
    Optional<ExtractionPage> findByJobIdAndPageNumberAndTenantId(@Param("jobId") UUID jobId,
                                                                 @Param("pageNumber") int pageNumber,
                                                                 @Param("tenantId") String tenantId);

    int countByJobIdAndStatus(UUID jobId, PageStatus status);
}
