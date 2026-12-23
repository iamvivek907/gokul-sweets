-- Keep the customer's requested arrival separate from the actual capacity window and ETA.
ALTER TABLE orders ADD COLUMN delivery_preferred_arrival time without time zone;
ALTER TABLE orders ADD CONSTRAINT orders_delivery_preferred_arrival_only
    CHECK (delivery_preferred_arrival IS NULL OR fulfillment_type = 'DELIVERY');
