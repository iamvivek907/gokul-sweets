ALTER TABLE staff_order_alerts
    ADD COLUMN support_case_id uuid REFERENCES customer_support_cases(id),
    ALTER COLUMN branch_id DROP NOT NULL,
    DROP CONSTRAINT staff_alert_source_check,
    DROP CONSTRAINT staff_order_alerts_kind_check;

ALTER TABLE staff_order_alerts
    ADD CONSTRAINT staff_alert_source_check CHECK (num_nonnulls(order_id,enquiry_id,support_case_id)=1),
    ADD CONSTRAINT staff_order_alerts_kind_check CHECK (
        (kind='SUPPORT_CUSTOMER_UPDATE' AND support_case_id IS NOT NULL AND target_staff_id IS NOT NULL)
        OR (support_case_id IS NULL AND branch_id IS NOT NULL AND kind IN (
            'NEW_ORDER','PREPARATION_SOON','PREPARATION_DUE','PREPARATION_OVERDUE',
            'READY_OVERDUE','NEW_OCCASION_REQUEST','OCCASION_ADVANCE_PAID','ACCEPTANCE_DUE',
            'ACCEPTANCE_BACKUP','ACCEPTANCE_MANAGER','ACCEPTANCE_TIMEOUT')));

CREATE INDEX delivery_operations_partner_delivered
    ON delivery_operations_audit(order_id,id DESC) WHERE action='PARTNER_DELIVERED';
