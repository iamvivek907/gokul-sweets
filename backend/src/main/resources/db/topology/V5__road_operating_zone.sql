-- The reviewed road geometry defines geography; this existing zone owns hours,
-- products and rider capacity. A composite FK prevents cross-branch assignments.
ALTER TABLE delivery_zones ADD CONSTRAINT uk_delivery_zone_branch_id UNIQUE (branch_id, id);
ALTER TABLE branch_zone_policy ADD COLUMN operating_zone_id bigint;
ALTER TABLE branch_zone_policy ADD CONSTRAINT fk_road_operating_zone
    FOREIGN KEY (branch_id, operating_zone_id) REFERENCES delivery_zones(branch_id, id);
