CREATE TABLE staff_device_sessions (
    id UUID PRIMARY KEY,
    token_hash CHAR(64) NOT NULL UNIQUE,
    staff_id BIGINT NOT NULL REFERENCES staff_users(id) ON DELETE CASCADE,
    parent_session_hash CHAR(64) NOT NULL REFERENCES staff_sessions(token_hash) ON DELETE CASCADE,
    branch_id BIGINT NOT NULL REFERENCES branches(id),
    role_id BIGINT NOT NULL REFERENCES roles(id),
    created_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    expires_at TIMESTAMPTZ NOT NULL,
    revoked_at TIMESTAMPTZ
);

CREATE INDEX staff_device_sessions_account ON staff_device_sessions(staff_id, branch_id)
    WHERE revoked_at IS NULL;
