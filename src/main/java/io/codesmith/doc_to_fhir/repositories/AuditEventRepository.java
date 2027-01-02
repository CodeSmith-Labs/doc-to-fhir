package io.codesmith.doc_to_fhir.repositories;

import io.codesmith.doc_to_fhir.domain.AuditEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface AuditEventRepository extends JpaRepository<AuditEvent, UUID> {

    List<AuditEvent> findByJobIdOrderByCreatedAtAsc(UUID jobId);

    @Query("""
            SELECT e FROM AuditEvent e
             WHERE e.jobId = :jobId
               AND e.tenantId = :tenantId
             ORDER BY e.createdAt ASC
            """)
    List<AuditEvent> findByJobIdAndTenantIdOrderByCreatedAtAsc(@Param("jobId") UUID jobId,
                                                               @Param("tenantId") String tenantId);
}
