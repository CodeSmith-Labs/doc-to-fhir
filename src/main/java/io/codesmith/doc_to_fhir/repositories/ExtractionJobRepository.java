package io.codesmith.doc_to_fhir.repositories;

import io.codesmith.doc_to_fhir.domain.ExtractionJob;
import io.codesmith.doc_to_fhir.domain.JobStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ExtractionJobRepository extends JpaRepository<ExtractionJob, UUID> {

    Optional<ExtractionJob> findByTenantIdAndDocumentSha256(String tenantId, String documentSha256);

    Optional<ExtractionJob> findByIdAndTenantId(UUID id, String tenantId);

    List<ExtractionJob> findTop50ByTenantIdOrderByCreatedAtDesc(String tenantId);

    @Modifying
    @Query("""
            UPDATE ExtractionJob j
               SET j.status = :newStatus,
                   j.updatedAt = :now
             WHERE j.id = :jobId
               AND j.status = :expectedStatus
            """)
    int transitionStatus(@Param("jobId") UUID jobId,
                         @Param("expectedStatus") JobStatus expectedStatus,
                         @Param("newStatus") JobStatus newStatus,
                         @Param("now") OffsetDateTime now);

    @Modifying
    @Query(value = """
            UPDATE extraction_job
               SET status = 'PROCESSING',
                   locked_by = :workerId,
                   heartbeat_at = :now,
                   updated_at = :now
             WHERE id = (
                   SELECT id FROM extraction_job
                    WHERE id = :jobId
                      AND status = 'PENDING'
                    FOR UPDATE SKIP LOCKED
             )
            """, nativeQuery = true)
    int claimJobWithLease(@Param("jobId") UUID jobId,
                          @Param("workerId") String workerId,
                          @Param("now") OffsetDateTime now);

    @Modifying
    @Query("""
            UPDATE ExtractionJob j
               SET j.heartbeatAt = :now,
                   j.updatedAt = :now
             WHERE j.id = :jobId
               AND j.status = 'PROCESSING'
               AND j.lockedBy = :workerId
            """)
    int renewHeartbeat(@Param("jobId") UUID jobId,
                       @Param("workerId") String workerId,
                       @Param("now") OffsetDateTime now);

    @Query("""
            SELECT j FROM ExtractionJob j
             WHERE j.status = 'PROCESSING'
               AND j.heartbeatAt IS NOT NULL
               AND j.heartbeatAt < :cutoff
            """)
    List<ExtractionJob> findStaleProcessingJobs(@Param("cutoff") OffsetDateTime cutoff);

    @Query("""
            SELECT j.id FROM ExtractionJob j
             WHERE j.status = 'PENDING'
             ORDER BY j.createdAt ASC
            """)
    List<UUID> findPendingJobIds();
}
