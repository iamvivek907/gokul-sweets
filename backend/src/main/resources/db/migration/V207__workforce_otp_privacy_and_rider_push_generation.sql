-- Opaque challenges exist for all requests. Only active roster members can receive an SMS.
ALTER TABLE workforce_otp_challenges ALTER COLUMN member_id DROP NOT NULL;
ALTER TABLE workforce_otp_challenges ALTER COLUMN provider_request DROP NOT NULL;
ALTER TABLE workforce_otp_challenges ADD COLUMN send_claimed_at timestamptz;
CREATE INDEX workforce_otp_pending_send ON workforce_otp_challenges(expires_at)
    WHERE member_id IS NOT NULL AND provider_request IS NULL AND send_claimed_at IS NULL;
ALTER TABLE rider_push_devices ADD COLUMN registration_generation uuid NOT NULL DEFAULT gen_random_uuid();
ALTER TABLE identity_exchange_limits DROP CONSTRAINT identity_exchange_limits_scope_check;
ALTER TABLE identity_exchange_limits ADD CONSTRAINT identity_exchange_limits_scope_check
    CHECK (scope IN ('SOURCE','PHONE','DEVICE','START_SOURCE','START_DEVICE','WORKFORCE_SOURCE','WORKFORCE_PHONE','WORKFORCE_VERIFY'));
