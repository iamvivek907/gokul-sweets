-- Keep the operator's resolution for each claim even when the print job is reclaimed.
CREATE TABLE print_claim_staff_resolution_receipts (
    print_job_id BIGINT NOT NULL REFERENCES print_jobs(id) ON DELETE CASCADE,
    claim_token VARCHAR(100) NOT NULL,
    agent_id VARCHAR(120) NOT NULL,
    PRIMARY KEY (print_job_id, claim_token)
);
