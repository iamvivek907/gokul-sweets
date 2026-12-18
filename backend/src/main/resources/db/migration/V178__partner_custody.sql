ALTER TABLE delivery_partner_fallback DROP CONSTRAINT delivery_partner_fallback_state_check;

ALTER TABLE delivery_partner_fallback ADD CONSTRAINT delivery_partner_fallback_state_check
    CHECK (state IN ('UNCERTAIN', 'CONFIRMED', 'RELEASED', 'COLLECTED', 'DELIVERED')
           AND (state NOT IN ('CONFIRMED', 'COLLECTED', 'DELIVERED') OR reference IS NOT NULL));

DROP INDEX delivery_partner_active_reference;
CREATE UNIQUE INDEX delivery_partner_active_reference ON delivery_partner_fallback(lower(reference))
    WHERE state IN ('UNCERTAIN', 'CONFIRMED', 'COLLECTED') AND reference IS NOT NULL;
