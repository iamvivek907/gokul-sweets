-- Existing unclassified windows may be recovered only by explicit administrator action.
ALTER TABLE delivery_capacity_windows ADD COLUMN recurring_legacy BOOLEAN NOT NULL DEFAULT FALSE;
UPDATE delivery_capacity_windows SET recurring_legacy = TRUE WHERE NOT recurring_managed;
