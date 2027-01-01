-- Existing windows have unknown provenance. Protect them like manually edited windows.
ALTER TABLE delivery_capacity_windows
    ADD COLUMN recurring_managed BOOLEAN NOT NULL DEFAULT FALSE;
