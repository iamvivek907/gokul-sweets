CREATE TABLE rider_devices (
    rider_id bigint PRIMARY KEY REFERENCES delivery_pilot_riders(id),
    token_hash char(64) NOT NULL UNIQUE,
    expires_at timestamptz NOT NULL,
    revoked boolean NOT NULL DEFAULT false,
    shift varchar(10) NOT NULL DEFAULT 'OFF_DUTY' CHECK (shift IN ('OFF_DUTY', 'ACTIVE', 'PAUSED')),
    last_seen timestamptz NOT NULL DEFAULT clock_timestamp()
);
