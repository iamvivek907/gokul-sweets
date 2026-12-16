CREATE TABLE delivery_trip_pickup_codes (
    trip_id uuid PRIMARY KEY REFERENCES delivery_trips(id) ON DELETE CASCADE,
    device_hash char(64) NOT NULL,
    code char(6) NOT NULL CHECK (code ~ '^[0-9]{6}$'),
    expires_at timestamptz NOT NULL,
    failed_attempts int NOT NULL DEFAULT 0 CHECK (failed_attempts BETWEEN 0 AND 5)
);
