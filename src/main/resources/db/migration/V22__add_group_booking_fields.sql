-- V22: Add shared group booking reference and guest ordinal metadata to appointments
ALTER TABLE appointments
    ADD COLUMN IF NOT EXISTS group_booking_id VARCHAR(64);

ALTER TABLE appointments
    ADD COLUMN IF NOT EXISTS group_guest_index INT;

ALTER TABLE appointments
    ADD COLUMN IF NOT EXISTS group_guest_count INT;

CREATE INDEX IF NOT EXISTS idx_appointments_group_booking_id
    ON appointments (tenant_id, group_booking_id);
