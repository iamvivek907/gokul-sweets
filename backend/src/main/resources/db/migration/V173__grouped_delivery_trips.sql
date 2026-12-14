CREATE TABLE delivery_order_points (
 order_id bigint PRIMARY KEY REFERENCES orders(id) ON DELETE CASCADE,
 latitude double precision NOT NULL CHECK (latitude BETWEEN -90 AND 90),
 longitude double precision NOT NULL CHECK (longitude BETWEEN -180 AND 180)
);
ALTER TABLE rider_devices ADD COLUMN latitude double precision CHECK (latitude BETWEEN -90 AND 90),
 ADD COLUMN longitude double precision CHECK (longitude BETWEEN -180 AND 180),
 ADD COLUMN location_at timestamptz;
CREATE TABLE delivery_trips (
 id uuid PRIMARY KEY,
 branch_id bigint NOT NULL REFERENCES branches(id),
 rider_id bigint NOT NULL REFERENCES delivery_pilot_riders(id),
 state varchar(20) NOT NULL CHECK (state IN ('OFFERED','ACCEPTED','IN_PROGRESS','COMPLETED','DECLINED','EXPIRED','CANCELLED')),
 offered_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 offer_expires_at timestamptz NOT NULL,
 depart_at timestamptz NOT NULL,
 return_at timestamptz NOT NULL,
 distance_metres bigint NOT NULL CHECK (distance_metres >= 0),
 estimated_cost numeric(12,2) NOT NULL CHECK (estimated_cost>=0),
 estimated_payout numeric(12,2) NOT NULL CHECK (estimated_payout>=0),
 updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
 FOREIGN KEY(rider_id,branch_id) REFERENCES delivery_pilot_riders(id,branch_id)
);
CREATE UNIQUE INDEX delivery_trip_one_future ON delivery_trips(rider_id) WHERE state IN ('OFFERED','ACCEPTED');
CREATE UNIQUE INDEX delivery_trip_one_running ON delivery_trips(rider_id) WHERE state='IN_PROGRESS';
CREATE TABLE delivery_trip_stops (
 trip_id uuid NOT NULL REFERENCES delivery_trips(id),
 order_id bigint NOT NULL REFERENCES orders(id),
 sequence integer NOT NULL CHECK (sequence BETWEEN 1 AND 3),
 eta timestamptz NOT NULL,
 active boolean NOT NULL DEFAULT true,
 PRIMARY KEY(trip_id,order_id),
 UNIQUE(trip_id,sequence)
);
CREATE UNIQUE INDEX delivery_trip_order_active ON delivery_trip_stops(order_id) WHERE active;
ALTER TABLE delivery_pilot_assignments ADD COLUMN trip_id uuid REFERENCES delivery_trips(id);
DROP INDEX uq_delivery_active_rider_window;
CREATE UNIQUE INDEX uq_delivery_active_rider_window ON delivery_pilot_assignments(rider_id,window_id)
 WHERE state IN ('ASSIGNED','DISPATCHED') AND trip_id IS NULL;
CREATE INDEX delivery_trip_offer_expiry ON delivery_trips(offer_expires_at) WHERE state='OFFERED';
CREATE TABLE delivery_trip_events (
 id bigserial PRIMARY KEY,
 trip_id uuid NOT NULL REFERENCES delivery_trips(id),
 kind varchar(20) NOT NULL,
 detail varchar(240) NOT NULL,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
