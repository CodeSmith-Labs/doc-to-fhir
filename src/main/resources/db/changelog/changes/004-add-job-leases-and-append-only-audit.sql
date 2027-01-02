--liquibase formatted sql

--changeset codesmith:004-add-job-lease-and-delivery-columns
ALTER TABLE extraction_job
    ADD COLUMN locked_by       VARCHAR(128),
    ADD COLUMN heartbeat_at    TIMESTAMPTZ,
    ADD COLUMN delivery_status VARCHAR(32),
    ADD COLUMN delivered_at    TIMESTAMPTZ;

CREATE INDEX idx_extraction_job_lease ON extraction_job(status, heartbeat_at);

--changeset codesmith:004-audit-event-restrict-delete
ALTER TABLE audit_event DROP CONSTRAINT IF EXISTS audit_event_job_id_fkey;
ALTER TABLE audit_event
    ADD CONSTRAINT audit_event_job_id_fkey
    FOREIGN KEY (job_id) REFERENCES extraction_job(id) ON DELETE RESTRICT;

--changeset codesmith:004-audit-event-append-only splitStatements:false
CREATE OR REPLACE FUNCTION prevent_audit_event_mutation()
RETURNS TRIGGER AS $$
BEGIN
    RAISE EXCEPTION 'audit_event is append-only; % operations are prohibited', TG_OP;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS trg_audit_event_append_only ON audit_event;
CREATE TRIGGER trg_audit_event_append_only
    BEFORE UPDATE OR DELETE ON audit_event
    FOR EACH ROW EXECUTE FUNCTION prevent_audit_event_mutation();
