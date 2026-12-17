ALTER TABLE delivery_partner_fallback DROP CONSTRAINT delivery_partner_fallback_state_check;

ALTER TABLE delivery_partner_fallback ADD CONSTRAINT delivery_partner_fallback_state_check
    CHECK (state IN ('UNCERTAIN', 'CONFIRMED', 'RELEASED', 'COLLECTED', 'DELIVERED', 'RETURNED')
           AND (state NOT IN ('CONFIRMED', 'COLLECTED', 'DELIVERED', 'RETURNED') OR reference IS NOT NULL));

CREATE INDEX delivery_operations_partner_return ON delivery_operations_audit(order_id, id DESC)
    WHERE action='PARTNER_RETURNED';
