-- A short, fenced claim prevents duplicate provider verification across application instances.
ALTER TABLE workforce_otp_challenges
    ADD COLUMN verification_owner uuid,
    ADD COLUMN verification_until timestamptz,
    ADD COLUMN verification_recovery_hash varchar(64),
    ADD COLUMN verification_proven boolean NOT NULL DEFAULT false,
    ADD CONSTRAINT workforce_otp_verification_claim_consistent CHECK (
        (verification_owner IS NULL AND verification_until IS NULL
            AND verification_recovery_hash IS NULL AND NOT verification_proven)
        OR (verification_owner IS NOT NULL AND verification_until IS NOT NULL)
    );
