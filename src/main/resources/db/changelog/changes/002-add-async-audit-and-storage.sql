--liquibase formatted sql

--changeset codesmith:002-add-async-audit-and-storage
ALTER TABLE extraction_job
    ADD COLUMN raw_pdf_object_key VARCHAR(512),
    ADD COLUMN content_type       VARCHAR(128),
    ADD COLUMN file_size_bytes    BIGINT,
    ADD COLUMN triage_outcome     VARCHAR(32),
    ADD COLUMN confidence         DOUBLE PRECISION,
    ADD COLUMN warnings_json      TEXT,
    ADD COLUMN dlq_reason         TEXT,
    ADD COLUMN retry_count        INT NOT NULL DEFAULT 0;

ALTER TABLE extraction_page
    ADD COLUMN image_object_key VARCHAR(512),
    ADD COLUMN confidence       DOUBLE PRECISION,
    ADD COLUMN dlq_flag         BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE audit_event (
    id           UUID PRIMARY KEY,
    job_id       UUID REFERENCES extraction_job(id) ON DELETE CASCADE,
    tenant_id    VARCHAR(64) NOT NULL,
    event_type   VARCHAR(64) NOT NULL,
    page_number  INT,
    details_json TEXT,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_audit_event_job_created ON audit_event(job_id, created_at);
CREATE INDEX idx_audit_event_tenant_type ON audit_event(tenant_id, event_type);
CREATE INDEX idx_extraction_job_tenant_status ON extraction_job(tenant_id, status);
