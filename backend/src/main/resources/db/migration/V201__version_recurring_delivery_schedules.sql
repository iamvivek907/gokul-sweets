-- An explicit recovery must match the exact schedule revision reviewed by staff.
ALTER TABLE delivery_recurring_windows ADD COLUMN revision BIGINT NOT NULL DEFAULT 0;
