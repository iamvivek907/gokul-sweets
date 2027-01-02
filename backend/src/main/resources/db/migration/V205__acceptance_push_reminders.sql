-- Keep monotonically increasing lease attempts; track consecutive failures separately.
ALTER TABLE staff_native_push_outbox ADD COLUMN failures integer NOT NULL DEFAULT 0;
ALTER TABLE rider_offer_push_outbox ADD COLUMN failures integer NOT NULL DEFAULT 0;
UPDATE staff_native_push_outbox SET failures=attempts WHERE state='QUEUED';
UPDATE rider_offer_push_outbox SET failures=attempts WHERE state='QUEUED';
CREATE INDEX staff_native_push_reminders ON staff_native_push_outbox(next_at)
    WHERE state='SENT' AND kind IN ('ACCEPTANCE_DUE','ACCEPTANCE_BACKUP','ACCEPTANCE_MANAGER');
CREATE INDEX rider_offer_push_reminders ON rider_offer_push_outbox(next_at) WHERE state='SENT';
