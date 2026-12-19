CREATE TABLE rider_payout_destinations (
    rider_id bigint PRIMARY KEY REFERENCES delivery_pilot_riders(id),
    version uuid NOT NULL,
    method text NOT NULL CHECK (method IN ('UPI', 'BANK')),
    label text NOT NULL,
    encrypted_details text NOT NULL
);

CREATE TABLE rider_confirmed_earnings (
    trip_id uuid PRIMARY KEY REFERENCES delivery_trips(id),
    amount numeric(12,2) NOT NULL CHECK (amount > 0),
    confirmed_by text NOT NULL,
    confirmed_at timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE rider_payout_requests (
    id uuid PRIMARY KEY,
    rider_id bigint NOT NULL REFERENCES delivery_pilot_riders(id),
    branch_id bigint NOT NULL REFERENCES branches(id),
    amount numeric(12,2) NOT NULL CHECK (amount > 0),
    method text NOT NULL CHECK (method IN ('UPI', 'BANK', 'CASH')),
    destination_version uuid,
    destination_label text,
    encrypted_details text,
    state text NOT NULL DEFAULT 'REQUESTED'
        CHECK (state IN ('REQUESTED', 'PROCESSING', 'PAID', 'DECLINED')),
    requested_at timestamptz NOT NULL DEFAULT now(),
    processing_by text,
    processing_at timestamptz,
    resolved_by text,
    resolved_at timestamptz,
    reference text,
    CHECK ((method = 'CASH') = (encrypted_details IS NULL))
);

CREATE INDEX rider_payout_requests_rider ON rider_payout_requests(rider_id, requested_at DESC);
CREATE INDEX rider_payout_requests_branch ON rider_payout_requests(branch_id, state, requested_at);
CREATE UNIQUE INDEX rider_payout_unique_transfer
    ON rider_payout_requests(upper(reference))
    WHERE method <> 'CASH' AND state = 'PAID';
CREATE UNIQUE INDEX rider_payout_one_open
    ON rider_payout_requests(rider_id) WHERE state IN ('REQUESTED', 'PROCESSING');
