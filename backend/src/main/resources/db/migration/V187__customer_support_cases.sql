CREATE TABLE customer_support_cases (
    id uuid PRIMARY KEY,
    environment varchar(8) NOT NULL CHECK (environment IN ('DEV','PROD')),
    subject_id uuid NOT NULL,
    branch_id bigint REFERENCES branches(id),
    order_id bigint REFERENCES orders(id),
    request_key uuid NOT NULL,
    category varchar(24) NOT NULL CHECK (category IN ('LATE','ITEMS','PAYMENT','GENERAL')),
    state varchar(16) NOT NULL DEFAULT 'NEW'
        CHECK (state IN ('NEW','ASSIGNED','WAITING','RESOLVED','REOPENED')),
    priority varchar(12) NOT NULL CHECK (priority IN ('NORMAL','URGENT')),
    assigned_staff_id bigint REFERENCES staff_users(id),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    needs_staff_since timestamptz DEFAULT clock_timestamp(),
    version bigint NOT NULL DEFAULT 0,
    UNIQUE (environment,subject_id,request_key)
);

CREATE INDEX customer_support_cases_owner_recent
    ON customer_support_cases (environment,subject_id,updated_at DESC,id);
CREATE INDEX customer_support_cases_branch_queue
    ON customer_support_cases (environment,branch_id,needs_staff_since,updated_at DESC);
CREATE UNIQUE INDEX customer_support_cases_order
    ON customer_support_cases (environment,subject_id,order_id) WHERE state<>'RESOLVED';

CREATE TABLE customer_support_case_attempts (
    environment varchar(8) NOT NULL,
    subject_id uuid NOT NULL,
    request_key uuid NOT NULL,
    case_id uuid NOT NULL REFERENCES customer_support_cases(id) ON DELETE CASCADE,
    PRIMARY KEY(environment,subject_id,request_key)
);

CREATE TABLE customer_support_case_events (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    case_id uuid NOT NULL REFERENCES customer_support_cases(id) ON DELETE CASCADE,
    action varchar(20) NOT NULL,
    staff_id bigint REFERENCES staff_users(id),
    message varchar(2000),
    internal boolean NOT NULL,
    recorded_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX customer_support_case_events_history ON customer_support_case_events(case_id,id);

ALTER TABLE customer_notification_events
    DROP CONSTRAINT customer_notification_events_target_type_check;
ALTER TABLE customer_notification_events
    ADD CONSTRAINT customer_notification_events_target_type_check
    CHECK (target_type IN ('ORDER','OCCASION','SUPPORT'));
