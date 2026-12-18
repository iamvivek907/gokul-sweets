CREATE TABLE delivery_checkout_pauses (
    branch_id BIGINT PRIMARY KEY REFERENCES branches(id),
    paused BOOLEAN NOT NULL,
    reason VARCHAR(240) NOT NULL,
    updated_by BIGINT NOT NULL REFERENCES staff_users(id),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE delivery_partner_fallback (
    order_id BIGINT PRIMARY KEY REFERENCES orders(id) ON DELETE CASCADE,
    booking_key UUID NOT NULL UNIQUE,
    reference VARCHAR(100),
    state VARCHAR(16) NOT NULL CHECK (state IN ('UNCERTAIN', 'CONFIRMED', 'RELEASED')),
    updated_by BIGINT NOT NULL REFERENCES staff_users(id),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    CHECK (state <> 'CONFIRMED' OR reference IS NOT NULL)
);

CREATE UNIQUE INDEX delivery_partner_active_reference ON delivery_partner_fallback(lower(reference))
    WHERE state <> 'RELEASED' AND reference IS NOT NULL;

CREATE TABLE delivery_operations_audit (
    id BIGSERIAL PRIMARY KEY,
    branch_id BIGINT NOT NULL REFERENCES branches(id),
    order_id BIGINT REFERENCES orders(id) ON DELETE CASCADE,
    actor_id BIGINT NOT NULL REFERENCES staff_users(id),
    action VARCHAR(30) NOT NULL,
    reason VARCHAR(240) NOT NULL,
    occurred_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX delivery_operations_audit_recent ON delivery_operations_audit(branch_id, id DESC);

ALTER TABLE delivery_trips ADD COLUMN forecast_at TIMESTAMPTZ;
ALTER TABLE delivery_trips ADD COLUMN forecast_road_based BOOLEAN NOT NULL DEFAULT FALSE;

CREATE TABLE delivery_custody_events (
    order_id BIGINT NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    state VARCHAR(12) NOT NULL CHECK (state IN ('DISPATCHED','DELIVERED')),
    rider_id BIGINT NOT NULL REFERENCES delivery_pilot_riders(id),
    trip_id UUID REFERENCES delivery_trips(id) ON DELETE SET NULL,
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (order_id, state)
);
