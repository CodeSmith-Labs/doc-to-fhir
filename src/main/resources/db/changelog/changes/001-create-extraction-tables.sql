--liquibase formatted sql

--changeset codesmith:001-create-extraction-tables
CREATE TABLE extraction_job (
    id                      UUID PRIMARY KEY,
    tenant_id               VARCHAR(64) NOT NULL,
    document_sha256         CHAR(64) NOT NULL,
    filename                VARCHAR(255) NOT NULL,
    status                  VARCHAR(32) NOT NULL, -- PENDING, PROCESSING, NEEDS_REVIEW, COMPLETED, FAILED
    total_pages             INT NOT NULL DEFAULT 0,
    completed_pages         INT NOT NULL DEFAULT 0,
    fhir_bundle_json        TEXT,
    validation_report_json  TEXT,
    error_message           TEXT,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_tenant_document_sha UNIQUE (tenant_id, document_sha256)
);

CREATE TABLE extraction_page (
    id                  UUID PRIMARY KEY,
    job_id              UUID NOT NULL REFERENCES extraction_job(id) ON DELETE CASCADE,
    page_number         INT NOT NULL,
    status              VARCHAR(32) NOT NULL, -- PENDING, COMPLETED, FAILED
    raw_llm_response    TEXT,
    parsed_json         TEXT,
    retry_count         INT NOT NULL DEFAULT 0,
    latency_ms          BIGINT,
    error_message       TEXT,
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_job_page UNIQUE (job_id, page_number)
);

CREATE INDEX idx_extraction_job_status ON extraction_job(status);
CREATE INDEX idx_extraction_page_job_status ON extraction_page(job_id, status);
