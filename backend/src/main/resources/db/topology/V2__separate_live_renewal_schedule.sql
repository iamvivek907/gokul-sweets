-- Renewal of published coverage has its own retry deadline and cannot consume a draft reset.
ALTER TABLE branch_zone_jobs
    ADD COLUMN live_renewal boolean NOT NULL DEFAULT false,
    ADD COLUMN renewal_due_at timestamptz NOT NULL DEFAULT '-infinity';
