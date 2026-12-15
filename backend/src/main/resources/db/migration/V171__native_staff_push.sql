CREATE TABLE staff_native_push_devices (
    session_id uuid PRIMARY KEY REFERENCES staff_device_sessions(id) ON DELETE CASCADE,
    platform varchar(7) NOT NULL CHECK (platform IN ('ANDROID','IOS')),
    token varchar(1024) NOT NULL,
    registered_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    UNIQUE(platform,token)
);

CREATE TABLE staff_native_push_outbox (
    id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
    session_id uuid NOT NULL REFERENCES staff_native_push_devices(session_id) ON DELETE CASCADE,
    event_id bigint REFERENCES staff_order_alerts(id) ON DELETE CASCADE,
    kind varchar(30) NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    next_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    state varchar(10) NOT NULL DEFAULT 'QUEUED' CHECK (state IN ('QUEUED','SENT','FAILED')),
    attempts integer NOT NULL DEFAULT 0,
    UNIQUE(session_id,event_id)
);
CREATE INDEX staff_native_push_outbox_pending ON staff_native_push_outbox(next_at) WHERE state='QUEUED';
