ALTER TABLE staff_device_sessions ADD COLUMN approval_hash VARCHAR(64);
UPDATE staff_device_sessions SET approval_hash = token_hash;
CREATE UNIQUE INDEX staff_device_approval_hash ON staff_device_sessions(approval_hash);

ALTER TABLE rider_devices ADD COLUMN approval_hash VARCHAR(64);
UPDATE rider_devices SET approval_hash = token_hash;
CREATE UNIQUE INDEX rider_device_approval_hash ON rider_devices(approval_hash);
