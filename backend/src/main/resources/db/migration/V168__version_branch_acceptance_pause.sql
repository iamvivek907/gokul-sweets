ALTER TABLE branch_order_acceptance_settings ADD COLUMN pause_token UUID;
UPDATE branch_order_acceptance_settings SET pause_token = gen_random_uuid() WHERE paused_at IS NOT NULL;
