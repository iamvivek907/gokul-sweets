CREATE TABLE delivery_branch_offer_rollout (
    branch_id bigint PRIMARY KEY REFERENCES branches(id),
    automated boolean NOT NULL,
    review_note varchar(240) NOT NULL CHECK (length(trim(review_note)) > 0),
    updated_by bigint NOT NULL REFERENCES staff_users(id),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
