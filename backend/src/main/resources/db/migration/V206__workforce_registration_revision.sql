-- Account-wide optimistic version protects registration edits and removals across branches.
ALTER TABLE staff_users ADD COLUMN workforce_otp_revision bigint NOT NULL DEFAULT 0;
ALTER TABLE delivery_pilot_riders ADD COLUMN workforce_otp_revision bigint NOT NULL DEFAULT 0;
