-- Workforce identity is opt-in, registered by an owner, and never a web or customer session.
CREATE TABLE workforce_otp_members (
    id uuid PRIMARY KEY,
    role varchar(8) NOT NULL CHECK (role IN ('staff','rider')),
    staff_id bigint REFERENCES staff_users(id),
    rider_id bigint REFERENCES delivery_pilot_riders(id),
    branch_id bigint NOT NULL REFERENCES branches(id),
    phone varchar(13) NOT NULL CHECK (phone ~ '^\+91[6-9][0-9]{9}$'),
    active boolean NOT NULL DEFAULT true,
    registered_by bigint NOT NULL REFERENCES staff_users(id),
    registered_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    CHECK ((role='staff' AND staff_id IS NOT NULL AND rider_id IS NULL)
        OR (role='rider' AND rider_id IS NOT NULL AND staff_id IS NULL))
);
CREATE UNIQUE INDEX workforce_otp_phone ON workforce_otp_members(role,phone) WHERE active;
CREATE UNIQUE INDEX workforce_otp_staff ON workforce_otp_members(staff_id) WHERE active AND staff_id IS NOT NULL;
CREATE UNIQUE INDEX workforce_otp_rider ON workforce_otp_members(rider_id) WHERE active AND rider_id IS NOT NULL;
CREATE TABLE workforce_otp_challenges (
    id uuid PRIMARY KEY,
    member_id uuid NOT NULL REFERENCES workforce_otp_members(id),
    provider_request varchar(512) NOT NULL,
    environment varchar(8) NOT NULL CHECK (environment IN ('DEV','PROD')),
    expires_at timestamptz NOT NULL,
    attempts integer NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 5),
    consumed boolean NOT NULL DEFAULT false
);
CREATE INDEX workforce_otp_expiry ON workforce_otp_challenges(expires_at);
ALTER TABLE staff_device_sessions ALTER COLUMN parent_session_hash DROP NOT NULL;
ALTER TABLE staff_device_sessions ADD COLUMN otp_registration_id uuid REFERENCES workforce_otp_members(id),
    ADD COLUMN otp_staff_updated_at timestamp,
    ADD CONSTRAINT staff_device_origin CHECK (
        (parent_session_hash IS NOT NULL AND otp_registration_id IS NULL AND otp_staff_updated_at IS NULL)
        OR (parent_session_hash IS NULL AND otp_registration_id IS NOT NULL AND otp_staff_updated_at IS NOT NULL)
    );
ALTER TABLE rider_devices ADD COLUMN otp_registration_id uuid REFERENCES workforce_otp_members(id);
ALTER TABLE identity_exchange_limits DROP CONSTRAINT identity_exchange_limits_scope_check;
ALTER TABLE identity_exchange_limits ADD CONSTRAINT identity_exchange_limits_scope_check
    CHECK (scope IN ('SOURCE','PHONE','DEVICE','START_SOURCE','START_DEVICE','WORKFORCE_SOURCE','WORKFORCE_PHONE'));
