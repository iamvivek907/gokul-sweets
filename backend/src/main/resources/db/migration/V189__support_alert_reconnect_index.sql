CREATE INDEX staff_order_alerts_support_assignee_latest
    ON staff_order_alerts(support_case_id,target_staff_id,id DESC) WHERE support_case_id IS NOT NULL;
