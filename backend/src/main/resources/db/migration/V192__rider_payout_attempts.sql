ALTER TABLE rider_payout_requests
    ADD COLUMN processing_attempt uuid,
    ADD COLUMN recovery_note text;
