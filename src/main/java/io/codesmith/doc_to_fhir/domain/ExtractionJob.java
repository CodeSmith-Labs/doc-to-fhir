package io.codesmith.doc_to_fhir.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "extraction_job")
@Getter
@Setter
@NoArgsConstructor
public class ExtractionJob {

    @Id
    private UUID id;

    @Column(name = "tenant_id", nullable = false, length = 64)
    private String tenantId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "document_sha256", nullable = false, length = 64, columnDefinition = "CHAR(64)")
    private String documentSha256;

    @Column(name = "filename", nullable = false, length = 255)
    private String filename;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private JobStatus status;

    @Column(name = "total_pages", nullable = false)
    private int totalPages;

    @Column(name = "completed_pages", nullable = false)
    private int completedPages;

    @Column(name = "raw_pdf_object_key", length = 512)
    private String rawPdfObjectKey;

    @Column(name = "content_type", length = 128)
    private String contentType;

    @Column(name = "file_size_bytes")
    private Long fileSizeBytes;

    @Enumerated(EnumType.STRING)
    @Column(name = "triage_outcome", length = 32)
    private TriageOutcome triageOutcome;

    @Column(name = "confidence")
    private Double confidence;

    @Column(name = "warnings_json", columnDefinition = "TEXT")
    private String warningsJson;

    @Column(name = "fhir_bundle_json", columnDefinition = "TEXT")
    private String fhirBundleJson;

    @Column(name = "validation_report_json", columnDefinition = "TEXT")
    private String validationReportJson;

    @Column(name = "error_message", columnDefinition = "TEXT")
    private String errorMessage;

    @Column(name = "dlq_reason", columnDefinition = "TEXT")
    private String dlqReason;

    @Column(name = "retry_count", nullable = false)
    private int retryCount;

    @Column(name = "locked_by", length = 128)
    private String lockedBy;

    @Column(name = "heartbeat_at")
    private OffsetDateTime heartbeatAt;

    @Column(name = "delivery_status", length = 32)
    private String deliveryStatus;

    @Column(name = "delivered_at")
    private OffsetDateTime deliveredAt;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    @PrePersist
    void onCreate() {
        OffsetDateTime now = OffsetDateTime.now();
        if (id == null) {
            id = UUID.randomUUID();
        }
        if (createdAt == null) {
            createdAt = now;
        }
        updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = OffsetDateTime.now();
    }
}
