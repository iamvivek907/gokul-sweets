-- Capacity remains attached to the original rider window. Persist the order-specific
-- arrival interval and kitchen timing separately; legacy orders keep NULL snapshots.
ALTER TABLE orders
    ADD COLUMN delivery_promise_start time without time zone,
    ADD COLUMN delivery_promise_end time without time zone,
    ADD COLUMN delivery_prepare_at timestamp without time zone,
    ADD COLUMN delivery_planned_ready_at timestamp without time zone,
    ADD COLUMN delivery_ready_deadline timestamp without time zone,
    ADD CONSTRAINT orders_delivery_promise_shape CHECK (
        (delivery_promise_start IS NULL AND delivery_promise_end IS NULL
            AND delivery_prepare_at IS NULL AND delivery_planned_ready_at IS NULL
            AND delivery_ready_deadline IS NULL)
        OR (fulfillment_type = 'DELIVERY' AND delivery_promise_start IS NOT NULL
            AND delivery_promise_end IS NOT NULL AND delivery_promise_start < delivery_promise_end
            AND delivery_prepare_at IS NOT NULL AND delivery_planned_ready_at IS NOT NULL
            AND delivery_ready_deadline IS NOT NULL
            AND delivery_prepare_at <= delivery_planned_ready_at
            AND delivery_planned_ready_at <= delivery_ready_deadline)
    );
