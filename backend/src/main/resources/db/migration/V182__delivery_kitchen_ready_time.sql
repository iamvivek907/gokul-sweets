ALTER TABLE orders ADD COLUMN delivery_ready_at TIMESTAMP;

-- Existing ready orders use their last recorded ready time. Older partner movements
-- overwrote that timestamp, so use order creation as a conservative lower bound.
UPDATE orders o
SET delivery_ready_at = CASE
    WHEN o.order_status = 'OUT_FOR_DELIVERY'
         OR EXISTS (SELECT 1 FROM delivery_operations_audit a
                    WHERE a.order_id = o.id AND a.action = 'PARTNER_RETURNED')
    THEN o.created_at
    ELSE o.updated_at
END
WHERE o.fulfillment_type = 'DELIVERY'
  AND (o.order_status = 'READY_FOR_DELIVERY'
       OR (o.order_status = 'OUT_FOR_DELIVERY' AND EXISTS (
           SELECT 1 FROM delivery_partner_fallback f
           WHERE f.order_id = o.id AND f.state = 'COLLECTED')));

-- Only actual kitchen preparation reopens the ready-hold clock. A courier
-- return can restore the ready status without changing the kitchen timestamp.
CREATE FUNCTION record_delivery_kitchen_ready_time() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF OLD.order_status = 'PREPARING' AND NEW.order_status = 'READY_FOR_DELIVERY' THEN
        NEW.delivery_ready_at := clock_timestamp() AT TIME ZONE 'Asia/Kolkata';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER orders_record_delivery_kitchen_ready_time
BEFORE UPDATE OF order_status ON orders
FOR EACH ROW EXECUTE FUNCTION record_delivery_kitchen_ready_time();
