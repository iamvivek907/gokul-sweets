CREATE TABLE staff_device_revocations (
 id bigserial PRIMARY KEY,
 device_id uuid NOT NULL,
 branch_id bigint NOT NULL REFERENCES branches(id),
 actor_id bigint NOT NULL REFERENCES staff_users(id),
 created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE TABLE rider_management_audit (
 id bigserial PRIMARY KEY,
 rider_id bigint NOT NULL REFERENCES delivery_pilot_riders(id),
 actor_id bigint NOT NULL REFERENCES staff_users(id),
 action varchar(30) NOT NULL,
 created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
