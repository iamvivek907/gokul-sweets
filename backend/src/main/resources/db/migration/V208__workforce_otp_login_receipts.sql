-- Store only the digest of a successfully committed credential for a short recovery interval.
ALTER TABLE workforce_otp_challenges
    ADD COLUMN recovery_token_hash varchar(64),
    ADD COLUMN recovery_until timestamptz,
    ADD CONSTRAINT workforce_otp_receipt_consistent CHECK (
        (recovery_token_hash IS NULL AND recovery_until IS NULL)
        OR (consumed AND recovery_token_hash IS NOT NULL AND recovery_until IS NOT NULL)
    );
