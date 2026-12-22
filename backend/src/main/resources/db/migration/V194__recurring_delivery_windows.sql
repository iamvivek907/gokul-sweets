CREATE TABLE delivery_recurring_windows (
    id BIGSERIAL PRIMARY KEY,
    zone_id BIGINT NOT NULL REFERENCES delivery_zones(id) ON DELETE CASCADE,
    starts_at TIME NOT NULL,
    ends_at TIME NOT NULL,
    weekday_mask INTEGER NOT NULL CHECK (weekday_mask BETWEEN 1 AND 127),
    rider_capacity INTEGER NOT NULL CHECK (rider_capacity BETWEEN 1 AND 1000),
    active BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE (zone_id, starts_at, ends_at),
    CHECK (ends_at > starts_at)
);
CREATE TABLE delivery_recurring_window_riders (
    template_id BIGINT NOT NULL REFERENCES delivery_recurring_windows(id) ON DELETE CASCADE,
    rider_id BIGINT NOT NULL REFERENCES delivery_pilot_riders(id),
    PRIMARY KEY (template_id, rider_id)
);
