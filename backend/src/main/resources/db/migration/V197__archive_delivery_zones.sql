-- Keep zone/window references for historical orders; archived zones cannot accept orders.
ALTER TABLE delivery_zones ADD COLUMN archived_at TIMESTAMPTZ;
ALTER TABLE delivery_zones ADD CONSTRAINT chk_archived_delivery_zone
    CHECK (archived_at IS NULL OR (NOT active AND rider_paused));
