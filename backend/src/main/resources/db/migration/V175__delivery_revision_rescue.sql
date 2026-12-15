-- A proposed amendment holds only its additional stops; the accepted original remains valid.
ALTER TABLE delivery_trips ADD COLUMN pending_revision boolean NOT NULL DEFAULT false;
DROP INDEX delivery_trip_one_future;
CREATE UNIQUE INDEX delivery_trip_one_future ON delivery_trips(rider_id) WHERE state IN ('OFFERED','ACCEPTED') AND NOT pending_revision;
CREATE UNIQUE INDEX delivery_trip_one_revision ON delivery_trips(revision_of) WHERE state='OFFERED' AND pending_revision;
ALTER TABLE delivery_trips DROP CONSTRAINT delivery_trips_state_check;
ALTER TABLE delivery_trips ADD CONSTRAINT delivery_trips_state_check CHECK (state IN ('OFFERED','ACCEPTED','IN_PROGRESS','COMPLETED','DECLINED','EXPIRED','CANCELLED','RESCUED'));
CREATE TABLE delivery_trip_rescues (
 original_trip_id uuid PRIMARY KEY REFERENCES delivery_trips(id),
 replacement_trip_id uuid NOT NULL UNIQUE REFERENCES delivery_trips(id),
 staff_id bigint NOT NULL REFERENCES staff_users(id),
 original_compensation numeric(12,2) NOT NULL CHECK (original_compensation>=0),
 replacement_compensation numeric(12,2) NOT NULL CHECK (replacement_compensation>=0),
 reason varchar(240) NOT NULL,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
