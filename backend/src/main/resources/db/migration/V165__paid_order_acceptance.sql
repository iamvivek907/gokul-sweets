CREATE TABLE branch_order_acceptance_settings (
    branch_id BIGINT PRIMARY KEY REFERENCES branches(id),
    enabled BOOLEAN NOT NULL DEFAULT FALSE,
    deadline_seconds INTEGER NOT NULL CHECK (deadline_seconds BETWEEN 180 AND 900),
    duty_lead_id BIGINT NOT NULL REFERENCES staff_users(id),
    backup_id BIGINT NOT NULL REFERENCES staff_users(id),
    manager_id BIGINT NOT NULL REFERENCES staff_users(id),
    paused_at TIMESTAMPTZ
);

CREATE TABLE paid_order_acceptance (
    order_id BIGINT PRIMARY KEY REFERENCES orders(id) ON DELETE CASCADE,
    branch_id BIGINT NOT NULL REFERENCES branches(id),
    state VARCHAR(16) NOT NULL DEFAULT 'PENDING'
        CHECK (state IN ('PENDING', 'ACCEPTED', 'DECLINED', 'TIMED_OUT', 'CANCELLED')),
    opened_at TIMESTAMPTZ NOT NULL,
    deadline TIMESTAMPTZ NOT NULL,
    next_action_at TIMESTAMPTZ NOT NULL,
    stage INTEGER NOT NULL DEFAULT 0 CHECK (stage BETWEEN 0 AND 2),
    duty_lead_id BIGINT NOT NULL REFERENCES staff_users(id),
    backup_id BIGINT NOT NULL REFERENCES staff_users(id),
    manager_id BIGINT NOT NULL REFERENCES staff_users(id),
    handler_id BIGINT REFERENCES staff_users(id),
    decided_at TIMESTAMPTZ,
    reconciled_at TIMESTAMPTZ
);

CREATE INDEX paid_order_acceptance_due ON paid_order_acceptance(next_action_at, order_id)
    WHERE state = 'PENDING' OR (state = 'TIMED_OUT' AND reconciled_at IS NULL);
CREATE INDEX paid_order_acceptance_branch ON paid_order_acceptance(branch_id, deadline)
    WHERE state = 'PENDING';

CREATE TABLE paid_order_acceptance_decisions (
    order_id BIGINT NOT NULL REFERENCES paid_order_acceptance(order_id) ON DELETE CASCADE,
    request_key UUID NOT NULL,
    actor_id BIGINT NOT NULL REFERENCES staff_users(id),
    action VARCHAR(12) NOT NULL CHECK (action IN ('ACCEPT', 'DECLINE')),
    reason VARCHAR(240),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (order_id, request_key)
);

CREATE TABLE paid_order_acceptance_escalations (
    order_id BIGINT NOT NULL REFERENCES paid_order_acceptance(order_id) ON DELETE CASCADE,
    stage INTEGER NOT NULL CHECK (stage BETWEEN 0 AND 3),
    target_staff_id BIGINT NOT NULL REFERENCES staff_users(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (order_id, stage)
);

ALTER TABLE staff_order_alerts ADD COLUMN target_staff_id BIGINT REFERENCES staff_users(id) ON DELETE CASCADE;
ALTER TABLE staff_order_alerts DROP CONSTRAINT staff_order_alerts_kind_check;
ALTER TABLE staff_order_alerts ADD CONSTRAINT staff_order_alerts_kind_check
    CHECK (kind IN ('NEW_ORDER','PREPARATION_SOON','PREPARATION_DUE','PREPARATION_OVERDUE',
        'READY_OVERDUE','NEW_OCCASION_REQUEST','OCCASION_ADVANCE_PAID','ACCEPTANCE_DUE',
        'ACCEPTANCE_BACKUP','ACCEPTANCE_MANAGER','ACCEPTANCE_TIMEOUT'));
