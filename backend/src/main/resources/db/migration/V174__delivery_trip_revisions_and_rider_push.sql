ALTER TABLE delivery_trips ADD COLUMN revision_of uuid REFERENCES delivery_trips(id);
ALTER TABLE rider_devices ADD COLUMN shift_started_at timestamptz NOT NULL DEFAULT clock_timestamp();
ALTER TABLE rider_devices ADD COLUMN location_accuracy double precision CHECK (location_accuracy BETWEEN 0 AND 100);
CREATE INDEX delivery_trips_revision_of ON delivery_trips(revision_of) WHERE revision_of IS NOT NULL;
CREATE TABLE rider_push_devices (
 rider_id bigint PRIMARY KEY REFERENCES rider_devices(rider_id) ON DELETE CASCADE,
 credential_hash varchar(64) NOT NULL,
 platform varchar(8) NOT NULL CHECK (platform IN ('ANDROID','IOS')),
 token varchar(1024) NOT NULL,
 UNIQUE(platform,token)
);
CREATE TABLE rider_offer_push_outbox (
 trip_id uuid PRIMARY KEY REFERENCES delivery_trips(id) ON DELETE CASCADE,
 state varchar(12) NOT NULL DEFAULT 'QUEUED' CHECK (state IN ('QUEUED','SENT','FAILED')),
 attempts integer NOT NULL DEFAULT 0,
 next_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE pickup_checkout_recovery (
 attempt_key varchar(100) PRIMARY KEY,
 environment varchar(8) NOT NULL,
 subject_id uuid NOT NULL,
 retired boolean NOT NULL DEFAULT false,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 FOREIGN KEY(environment,subject_id) REFERENCES verified_customer_subjects(environment,id)
);
