CREATE INDEX order_idempotency_retired_delivery_cleanup
ON order_idempotency (created_at, id)
WHERE order_id IS NULL AND request_hash LIKE '!%';
