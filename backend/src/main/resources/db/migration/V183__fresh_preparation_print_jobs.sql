ALTER TABLE print_jobs ADD COLUMN preparation_audit_id BIGINT
    REFERENCES delivery_operations_audit(id) ON DELETE SET NULL;

CREATE UNIQUE INDEX uq_print_job_fresh_preparation
    ON print_jobs(preparation_audit_id) WHERE preparation_audit_id IS NOT NULL;
