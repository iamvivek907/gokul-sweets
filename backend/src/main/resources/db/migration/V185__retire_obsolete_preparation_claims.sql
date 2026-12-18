-- An automatic ticket belongs to the preparation that requested it.
CREATE VIEW obsolete_preparation_print_jobs AS
SELECT j.id
FROM print_jobs j
JOIN kot k ON k.id = j.kot_id
JOIN orders o ON o.id = k.order_id
WHERE (j.purpose = 'INITIAL_KOT' AND o.delivery_preparation_audit_id IS NOT NULL)
   OR (j.purpose = 'FRESH_PREPARATION'
       AND (o.order_status <> 'PREPARING'
            OR j.preparation_audit_id IS NULL
            OR o.delivery_preparation_audit_id IS DISTINCT FROM j.preparation_audit_id));

UPDATE print_jobs j
SET status = 'SUPERSEDED', next_attempt_at = NULL, updated_at = CURRENT_TIMESTAMP
FROM obsolete_preparation_print_jobs obsolete
WHERE obsolete.id = j.id AND j.status IN ('QUEUED', 'FAILED');

-- Lock in-flight original tickets as well so a concurrent failure cannot
-- requeue one as the remake starts. Keep its receipt available for the agent.
CREATE FUNCTION retire_initial_ticket_on_remake() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE print_jobs j
    SET status = CASE WHEN j.status = 'CLAIMED' THEN j.status ELSE 'SUPERSEDED' END,
        next_attempt_at = NULL, updated_at = CURRENT_TIMESTAMP
    FROM kot k
    WHERE k.id = j.kot_id AND k.order_id = NEW.id
      AND j.purpose = 'INITIAL_KOT' AND j.status IN ('QUEUED', 'FAILED', 'CLAIMED');
    RETURN NEW;
END;
$$;

CREATE TRIGGER orders_retire_initial_ticket_on_remake
AFTER UPDATE OF delivery_preparation_audit_id ON orders
FOR EACH ROW WHEN (OLD.delivery_preparation_audit_id IS NULL
                   AND NEW.delivery_preparation_audit_id IS NOT NULL)
EXECUTE FUNCTION retire_initial_ticket_on_remake();
