-- Keep the last remake ID after preparation so later attempts cannot reuse it.
ALTER TABLE orders ADD COLUMN delivery_preparation_audit_id BIGINT;

UPDATE orders o
SET delivery_preparation_audit_id = recent.audit_id
FROM (
    SELECT k.order_id, max(j.preparation_audit_id) AS audit_id
    FROM print_jobs j JOIN kot k ON k.id=j.kot_id
    WHERE j.purpose='FRESH_PREPARATION' AND j.preparation_audit_id IS NOT NULL
    GROUP BY k.order_id
) recent
WHERE o.id=recent.order_id;

UPDATE print_jobs j
SET status='SUPERSEDED', next_attempt_at=NULL, updated_at=CURRENT_TIMESTAMP
FROM kot k JOIN orders o ON o.id=k.order_id
WHERE j.kot_id=k.id AND j.purpose='FRESH_PREPARATION'
  AND j.status IN ('QUEUED','FAILED')
  AND (o.order_status<>'PREPARING'
       OR o.delivery_preparation_audit_id IS DISTINCT FROM j.preparation_audit_id
       OR j.preparation_audit_id IS NULL);

-- Finished preparation retires unprinted work. Preserve a live claim so a
-- printer that already picked up the job can still reconcile its outcome.
CREATE FUNCTION retire_completed_delivery_remake() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE print_jobs j
    SET status=CASE WHEN j.status='CLAIMED' THEN j.status ELSE 'SUPERSEDED' END,
        next_attempt_at=NULL, updated_at=CURRENT_TIMESTAMP
    FROM kot k
    WHERE k.id=j.kot_id AND k.order_id=NEW.id
      AND j.purpose='FRESH_PREPARATION' AND j.preparation_audit_id=OLD.delivery_preparation_audit_id
      AND j.status IN ('QUEUED','FAILED','CLAIMED');
    RETURN NEW;
END;
$$;

CREATE TRIGGER orders_retire_completed_delivery_remake
AFTER UPDATE OF order_status ON orders
FOR EACH ROW WHEN (OLD.order_status='PREPARING' AND NEW.order_status<>'PREPARING'
                   AND OLD.delivery_preparation_audit_id IS NOT NULL)
EXECUTE FUNCTION retire_completed_delivery_remake();
