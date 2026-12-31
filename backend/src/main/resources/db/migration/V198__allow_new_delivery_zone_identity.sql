-- Only live zones reserve a name; historical rows retain their original identity.
ALTER TABLE delivery_zones DROP CONSTRAINT uk_delivery_zone_branch_area;
CREATE UNIQUE INDEX uk_live_delivery_zone_branch_area
    ON delivery_zones (branch_id, locality_key, postal_code)
    WHERE archived_at IS NULL;
