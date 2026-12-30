-- Existing branches retain strict profitability checks until an owner explicitly approves tier pricing.
ALTER TABLE branch_zone_policy
    ADD COLUMN pricing_mode text NOT NULL DEFAULT 'STRICT_COST'
    CHECK (pricing_mode IN ('STRICT_COST', 'PUBLISHED_TIER'));
