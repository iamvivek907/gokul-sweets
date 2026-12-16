CREATE TABLE delivery_partner_booking_keys (
    booking_key UUID PRIMARY KEY,
    order_id BIGINT NOT NULL REFERENCES orders(id) ON DELETE CASCADE
);

CREATE INDEX delivery_partner_booking_keys_order ON delivery_partner_booking_keys(order_id);

INSERT INTO delivery_partner_booking_keys(booking_key, order_id)
SELECT booking_key, order_id FROM delivery_partner_fallback;
