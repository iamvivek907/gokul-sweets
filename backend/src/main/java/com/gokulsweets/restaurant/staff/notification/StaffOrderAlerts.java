package com.gokulsweets.restaurant.staff.notification;

import com.gokulsweets.restaurant.config.ApplicationClock;
import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.entity.Order;
import com.gokulsweets.restaurant.order.enums.OrderStatus;
import com.gokulsweets.restaurant.order.repository.OrderRepository;
import com.gokulsweets.restaurant.order.service.PreparationEligibility;
import com.gokulsweets.restaurant.order.service.PreparationEligibilityService;

import lombok.RequiredArgsConstructor;

import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** Backend staff order alerts contract and implementation. */
@Service
@RequiredArgsConstructor
public class StaffOrderAlerts {

    private final JdbcTemplate jdbc;

    private final EnhancementProperties flags;

    private final Environment environment;

    private final StaffAlertProperties properties;

    private final OrderRepository orders;

    private final PreparationEligibilityService preparation;

    private final Clock inventoryClock;

    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("dd MMM yyyy, h:mm a", java.util.Locale.ENGLISH);

    /** The eligible value. */
    public static final String ELIGIBLE = AppConstant.STAFF_ORDER_ALERTS_ELIGIBLE;

    /**
     * Immutable event data contract.
     *
     * @param id the id
     * @param orderId the order id
     * @param orderNumber the order number
     * @param branchId the branch id
     * @param kind the kind
     * @param title the title
     * @param message the message
     * @param scheduledAt the scheduled at
     * @param createdAt the created at
     * @param enquiryId the enquiry id
     * @param targetUrl the target url
     * @param customerOrderNumber the customer order number
     */
    public record Event(
            long id,
            long orderId,
            String orderNumber,
            long branchId,
            String kind,
            String title,
            String message,
            LocalDateTime scheduledAt,
            java.time.Instant createdAt,
            java.util.UUID enquiryId,
            String targetUrl,
            Long customerOrderNumber) {

        /**
         * Creates a event instance.
         *
         * @param id the id
         * @param orderId the order id
         * @param orderNumber the order number
         * @param branchId the branch id
         * @param kind the kind
         * @param title the title
         * @param message the message
         * @param scheduledAt the scheduled at
         * @param createdAt the created at
         */
        public Event(
                long id,
                long orderId,
                String orderNumber,
                long branchId,
                String kind,
                String title,
                String message,
                LocalDateTime scheduledAt,
                java.time.Instant createdAt) {
            this(
                    id,
                    orderId,
                    orderNumber,
                    branchId,
                    kind,
                    title,
                    message,
                    scheduledAt,
                    createdAt,
                    null,
                    "/admin/orders/" + orderNumber,
                    null);
        }
    }

    /**
     * Immutable message data contract.
     *
     * @param event the event
     * @param readAt the read at
     * @param actionRequired the action required
     * @param pushState the push state
     * @param emailState the email state
     */
    public record Message(
            Event event,
            java.time.Instant readAt,
            boolean actionRequired,
            String pushState,
            String emailState) {}

    /**
     * Immutable page data contract.
     *
     * @param messages the messages
     * @param unreadCount the unread count
     * @param nextBefore the next before
     * @param readThrough the read through
     */
    public record Page(
            List<Message> messages, long unreadCount, Long nextBefore, long readThrough) {

        /**
         * Creates a page instance.
         *
         * @param messages the messages
         * @param unreadCount the unread count
         * @param nextBefore the next before
         */
        public Page(List<Message> messages, long unreadCount, Long nextBefore) {
            this(messages, unreadCount, nextBefore, 0);
        }
    }

    /**
     * Returns whether the configured prerequisites for this feature are enabled.
     *
     * @return the {@code boolean} result
     */
    public boolean enabled() {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(StaffOrderAlerts.class, "enabled()");
        try {
            return flags.isStaffOrderAlerts()
                    && flags.isSecureStaffSessions()
                    && environment.getProperty(
                            "gokul.environment-isolation.enabled", Boolean.class, false)
                    && environment.getProperty(
                            "gokul.web.environment-cors-enabled", Boolean.class, false)
                    && List.of("DEV", "PROD").contains(scope());
        } finally {
            MethodTiming.finish(__gokulMethodStartedNanos, StaffOrderAlerts.class, "enabled()");
        }
    }

    /**
     * Returns scope information for staff order alerts.
     *
     * @return the {@code String} result
     */
    public String scope() {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(StaffOrderAlerts.class, "scope()");
        try {
            return environment.getProperty("gokul.environment-isolation.environment", "");
        } finally {
            MethodTiming.finish(__gokulMethodStartedNanos, StaffOrderAlerts.class, "scope()");
        }
    }

    /**
     * Returns now information for staff order alerts.
     *
     * @return the value of {@code LocalDateTime.ofInstant(inventoryClock.instant(),
     *     ApplicationClock.BUSINESS_ZONE)}
     */
    public LocalDateTime now() {
        final long __gokulMethodStartedNanos = MethodTiming.start(StaffOrderAlerts.class, "now()");
        try {
            return LocalDateTime.ofInstant(
                    inventoryClock.instant(), ApplicationClock.BUSINESS_ZONE);
        } finally {
            MethodTiming.finish(__gokulMethodStartedNanos, StaffOrderAlerts.class, "now()");
        }
    }

    /**
     * Reminders minutes.
     *
     * @return the reminder minutes result
     */
    public int reminderMinutes() {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(StaffOrderAlerts.class, "reminderMinutes()");
        try {
            return Math.max(1, Math.min(60, properties.getReminderMinutes()));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, StaffOrderAlerts.class, "reminderMinutes()");
        }
    }

    /**
     * Escalations minutes.
     *
     * @return the escalation minutes result
     */
    public int escalationMinutes() {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(StaffOrderAlerts.class, "escalationMinutes()");
        try {
            return Math.max(1, Math.min(60, properties.getEscalationMinutes()));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, StaffOrderAlerts.class, "escalationMinutes()");
        }
    }

    /**
     * Payments confirmed.
     *
     * @param paymentId the payment id
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void paymentConfirmed(long paymentId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(StaffOrderAlerts.class, "paymentConfirmed(long)");
        try {
            if (!enabled()) return;
            jdbc.update(
                    """
INSERT INTO staff_order_alerts(environment, event_key, order_id, branch_id, kind, required_permission, title, message)
SELECT ?, 'paid:' || o.id, o.id, o.branch_id, 'NEW_ORDER', 'ORDER_VIEW', LEFT('New paid order · ' || b.name, 160),
  'Order ' || COALESCE('#' || o.customer_order_number::text,o.order_number) || ' is confirmed. ' || CASE WHEN s.id IS NULL THEN 'Open the delivery order for its service window.'
  ELSE 'Pickup ' || to_char(s.slot_date, 'DD Mon YYYY') || ', ' || to_char(s.start_time, 'HH12:MI AM') || ' IST. Check the preparation queue.' END
FROM payments p JOIN orders o ON o.id = p.order_id JOIN branches b ON b.id = o.branch_id
LEFT JOIN pickup_slots s ON s.id = o.pickup_slot_id
LEFT JOIN paid_order_acceptance a ON a.order_id = o.id
WHERE a.order_id IS NULL AND p.id = ? AND p.payment_status = 'PAID' AND o.order_status = 'CONFIRMED'
ON CONFLICT(environment, event_key) DO NOTHING
""",
                    scope(),
                    paymentId);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, StaffOrderAlerts.class, "paymentConfirmed(long)");
        }
    }

    /**
     * Pickups transferred.
     *
     * @param order the order
     * @param requestKey the request key
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void pickupTransferred(Order order, java.util.UUID requestKey) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        StaffOrderAlerts.class, "pickupTransferred(Order,java.util.UUID)");
        try {
            if (!enabled()) return;
            jdbc.update(
                    """
INSERT INTO staff_order_alerts(environment,event_key,order_id,branch_id,kind,required_permission,title,message)
VALUES (?,?,?,?,'NEW_ORDER','ORDER_VIEW','Pickup order transferred to your branch',?)
ON CONFLICT(environment,event_key) DO NOTHING
""",
                    scope(),
                    "transfer:" + requestKey,
                    order.getId(),
                    order.getBranch().getId(),
                    "Order "
                            + (order.getCustomerOrderNumber() == null
                                    ? order.getOrderNumber()
                                    : "#" + order.getCustomerOrderNumber())
                            + " · "
                            + order.getBranch().getName()
                            + ". Check its updated pickup time and preparation queue.");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    StaffOrderAlerts.class,
                    "pickupTransferred(Order,java.util.UUID)");
        }
    }

    /**
     * Occasions changed.
     *
     * @param id the id
     * @param advance the advance
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void occasionChanged(java.util.UUID id, boolean advance) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        StaffOrderAlerts.class, "occasionChanged(java.util.UUID,boolean)");
        try {
            if (!enabled()) return;
            jdbc.update(
                    """
INSERT INTO staff_order_alerts(environment,event_key,enquiry_id,branch_id,kind,required_permission,title,message)
SELECT environment,?||id,id,branch_id,?,'ORDER_VIEW',?,
 occasion_type||' · '||to_char(service_date,'DD Mon YYYY')||' IST. '||?
FROM occasion_enquiries WHERE id=? AND environment=?
ON CONFLICT(environment,event_key) DO NOTHING
""",
                    advance ? "occasion-advance:" : "occasion-request:",
                    advance ? "OCCASION_ADVANCE_PAID" : "NEW_OCCASION_REQUEST",
                    advance
                            ? "Bulk advance verified · plan production"
                            : "New occasion request · review quote",
                    advance
                            ? "Review the dedicated production totals and packing plan."
                            : "Review quantities, packing and readiness before quoting.",
                    id,
                    scope());
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    StaffOrderAlerts.class,
                    "occasionChanged(java.util.UUID,boolean)");
        }
    }

    /**
     * Records one generic alert for the current assignee in the same transaction as a customer's
     * reply or reopen. The case text stays in the authorized support inbox.
     *
     * @param environment the verified customer's environment
     * @param reference the case receiving the update
     * @param version the committed version identifying the update
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void supportCustomerUpdated(String environment, java.util.UUID reference, long version) {
        final long started =
                MethodTiming.start(
                        StaffOrderAlerts.class,
                        "supportCustomerUpdated(String,java.util.UUID,long)");
        try {
            if (!enabled() || !scope().equals(environment)) return;
            jdbc.update(
                    """
INSERT INTO staff_order_alerts(environment,event_key,support_case_id,branch_id,target_staff_id,kind,
    required_permission,title,message)
SELECT environment, ?, id, branch_id, assigned_staff_id, 'SUPPORT_CUSTOMER_UPDATE',
    'CUSTOMER_VIEW', 'Customer support needs your reply', 'Open the support inbox to review the update.'
FROM customer_support_cases WHERE environment=? AND id=? AND assigned_staff_id IS NOT NULL
ON CONFLICT(environment,event_key) DO NOTHING
""",
                    "support-customer:" + reference + ":" + version,
                    environment,
                    reference);
        } finally {
            MethodTiming.finish(
                    started,
                    StaffOrderAlerts.class,
                    "supportCustomerUpdated(String,java.util.UUID,long)");
        }
    }

    /**
     * Occasions reviewed.
     *
     * @param id the id
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void occasionReviewed(java.util.UUID id) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(StaffOrderAlerts.class, "occasionReviewed(java.util.UUID)");
        try {
            if (!enabled()) return;
            jdbc.update(
                    "INSERT INTO staff_order_alert_reads(event_id,staff_id) SELECT e.id,u.id FROM"
                        + " staff_order_alerts e JOIN staff_users u ON TRUE WHERE e.environment=?"
                        + " AND e.enquiry_id=? AND e.kind='NEW_OCCASION_REQUEST' AND "
                            + ELIGIBLE
                            + " ON CONFLICT DO NOTHING",
                    scope(),
                    id);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    StaffOrderAlerts.class,
                    "occasionReviewed(java.util.UUID)");
        }
    }

    /** Generates reminders. */
    @Transactional
    public void generateReminders() {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(StaffOrderAlerts.class, "generateReminders()");
        try {
            if (!enabled()) return;
            // Process all live waiting/preparing orders in bounded keyset pages; no dependency on
            // portal traffic.
            long after = 0;
            while (true) {
                var ids =
                        jdbc.query(
                                "SELECT o.id FROM orders o WHERE o.id > ? AND"
                                    + " (o.order_status='PREPARING' OR (o.order_status='CONFIRMED'"
                                    + " AND "
                                        + com.gokulsweets.restaurant.order.acceptance
                                                .OrderAcceptance.PREPARATION_ALLOWED
                                        + ")) ORDER BY o.id LIMIT 100",
                                (rs, row) -> rs.getLong(1),
                                after);
                if (ids.isEmpty()) return;
                for (long id : ids) {
                    Order order = orders.findById(id).orElse(null);
                    if (order == null) continue;
                    try {
                        var schedule = schedule(order);
                        LocalDateTime now = now(),
                                due = schedule.eligibleAt(),
                                pickup = schedule.pickupAt();
                        if (order.getOrderStatus() == OrderStatus.CONFIRMED) {
                            if (!now.isBefore(due.minusMinutes(reminderMinutes()))
                                    && now.isBefore(due))
                                record(
                                        order,
                                        "PREPARATION_SOON",
                                        "ORDER_START_PREPARATION",
                                        due,
                                        "Preparation opens soon",
                                        "Preparation opens at "
                                                + TIME.format(due)
                                                + " IST. Check ingredients and the queue; start"
                                                + " only when eligible.");
                            else if (!now.isBefore(due) && now.isBefore(pickup))
                                record(
                                        order,
                                        "PREPARATION_DUE",
                                        "ORDER_START_PREPARATION",
                                        due,
                                        "Time to start preparation",
                                        "The preparation window is open. Start preparation for"
                                                + " pickup/service at "
                                                + TIME.format(pickup)
                                                + " IST.");
                        }
                        if (!now.isBefore(pickup)
                                && (now.isBefore(pickup.plusDays(1))
                                        || properties.isRecurringPreparationReminders())) {
                            boolean waiting = order.getOrderStatus() == OrderStatus.CONFIRMED;
                            record(
                                    order,
                                    waiting ? "PREPARATION_OVERDUE" : "READY_OVERDUE",
                                    waiting ? "ORDER_START_PREPARATION" : "ORDER_MARK_READY",
                                    pickup,
                                    waiting
                                            ? "Preparation is overdue"
                                            : "Order is not ready on time",
                                    "Booked pickup/service time "
                                            + TIME.format(pickup)
                                            + " IST has passed. "
                                            + (waiting
                                                    ? "Preparation has not started."
                                                    : "The order is still preparing.")
                                            + " Take action and communicate any revised estimate to"
                                            + " the customer.");
                        }
                    } catch (IllegalStateException incompleteSchedule) {
                        // A missing legacy window must not prevent other branches' reminders. The
                        // order stays in its queue.
                    }
                }
                after = ids.getLast();
            }
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, StaffOrderAlerts.class, "generateReminders()");
        }
    }

    /**
     * Records staff order alerts data.
     *
     * <p>Reads {@code order_corrections}.
     *
     * <p>Writes {@code staff_order_alerts}.
     *
     * @param order the order supplied to this method
     * @param kind the kind supplied to this method
     * @param permission the permission supplied to this method
     * @param scheduled the scheduled supplied to this method
     * @param title the title supplied to this method
     * @param message the message supplied to this method
     */
    private void record(
            Order order,
            String kind,
            String permission,
            LocalDateTime scheduled,
            String title,
            String message) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        StaffOrderAlerts.class,
                        "record(Order,String,String,LocalDateTime,String,String)");
        try {
            jdbc.update(
                    """
INSERT INTO staff_order_alerts(environment, event_key, order_id, branch_id, kind, required_permission,
  title, message, scheduled_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
ON CONFLICT(environment, event_key) DO NOTHING
""",
                    scope(),
                    reminderKey(order.getId(), kind, scheduled)
                            + (Boolean.TRUE.equals(
                                            jdbc.queryForObject(
                                                    "SELECT EXISTS(SELECT 1 FROM order_corrections"
                                                        + " WHERE order_id=? AND kind='TRANSFER')",
                                                    Boolean.class,
                                                    order.getId()))
                                    ? ":branch:" + order.getBranch().getId()
                                    : ""),
                    order.getId(),
                    order.getBranch().getId(),
                    kind,
                    permission,
                    title,
                    "Order "
                            + (order.getCustomerOrderNumber() == null
                                    ? order.getOrderNumber()
                                    : "#" + order.getCustomerOrderNumber())
                            + " · "
                            + order.getBranch().getName()
                            + ". "
                            + message,
                    Timestamp.valueOf(scheduled));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    StaffOrderAlerts.class,
                    "record(Order,String,String,LocalDateTime,String,String)");
        }
    }

    /**
     * Reminders key.
     *
     * @param orderId the order id
     * @param kind the kind
     * @param scheduled the scheduled
     * @return the reminder key result
     */
    String reminderKey(long orderId, String kind, LocalDateTime scheduled) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        StaffOrderAlerts.class, "reminderKey(long,String,LocalDateTime)");
        try {
            String key = orderId + ":" + kind + ":" + scheduled;
            if (properties.isRecurringPreparationReminders()
                    && List.of("PREPARATION_DUE", "PREPARATION_OVERDUE", "READY_OVERDUE")
                            .contains(kind)) {
                int minutes = Math.max(2, Math.min(30, properties.getRepeatMinutes()));
                long elapsed =
                        Math.max(0, java.time.Duration.between(scheduled, now()).toMinutes());
                key += ":repeat:" + (elapsed / minutes);
            }
            return key;
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    StaffOrderAlerts.class,
                    "reminderKey(long,String,LocalDateTime)");
        }
    }

    /**
     * Returns schedule information for staff order alerts.
     *
     * @param order the order supplied to this method
     * @return the value of {@code preparation.evaluate(view, now())}
     */
    private PreparationEligibility schedule(Order order) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(StaffOrderAlerts.class, "schedule(Order)");
        try {
            // Evaluate a snapshot so a PREPARING entity is never mutated back to CONFIRMED.
            Order view = new Order();
            view.setOrderStatus(OrderStatus.CONFIRMED);
            view.setBranch(order.getBranch());
            view.setPickupSlot(order.getPickupSlot());
            view.setPickupType(order.getPickupType());
            view.setFulfillmentType(order.getFulfillmentType());
            view.setDeliveryWindowId(order.getDeliveryWindowId());
            return preparation.evaluate(view, now());
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, StaffOrderAlerts.class, "schedule(Order)");
        }
    }

    /**
     * Returns actionable information for staff order alerts.
     *
     * @param event the event supplied to this method
     * @return the {@code boolean} result
     */
    @Transactional(readOnly = true)
    public boolean actionable(Event event) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(StaffOrderAlerts.class, "actionable(Event)");
        try {
            if (event.kind().equals("SUPPORT_CUSTOMER_UPDATE"))
                return flags.isCustomerSupport()
                        && flags.isCustomerOtpIdentity()
                        && Boolean.TRUE.equals(
                                jdbc.queryForObject(
                                        """
SELECT EXISTS (SELECT 1 FROM staff_order_alerts e JOIN customer_support_cases c
 ON c.id=e.support_case_id AND c.environment=e.environment
 WHERE e.id=? AND e.environment=? AND c.assigned_staff_id=e.target_staff_id
 AND c.branch_id IS NOT DISTINCT FROM e.branch_id AND c.needs_staff_since IS NOT NULL)
""",
                                        Boolean.class,
                                        event.id(),
                                        scope()));
            if (event.enquiryId() != null)
                return Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "SELECT EXISTS(SELECT 1 FROM occasion_enquiries WHERE id=? AND"
                                        + " environment=? AND status IN "
                                        + (event.kind().equals("NEW_OCCASION_REQUEST")
                                                ? "('REQUESTED')"
                                                : "('PAID','CONFIRMED') AND EXISTS(SELECT 1 FROM"
                                                        + " occasion_production_allocations a WHERE"
                                                        + " a.enquiry_id=occasion_enquiries.id AND"
                                                        + " a.state='COMMITTED' AND"
                                                        + " a.production_approved_at IS NULL AND"
                                                        + " a.ready_quantity=0)")
                                        + ")",
                                Boolean.class,
                                event.enquiryId(),
                                scope()));
            if (event.kind().startsWith("ACCEPTANCE_")) {
                int stage =
                        switch (event.kind()) {
                            case "ACCEPTANCE_DUE" -> 0;
                            case "ACCEPTANCE_BACKUP" -> 1;
                            case "ACCEPTANCE_MANAGER" -> 2;
                            default -> 3;
                        };
                return Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                """
SELECT EXISTS (SELECT 1 FROM paid_order_acceptance a
JOIN orders o ON o.id=a.order_id WHERE a.order_id=? AND a.branch_id=? AND o.branch_id=a.branch_id
AND ((?=3 AND a.state='TIMED_OUT') OR
     (a.state='PENDING' AND o.order_status='CONFIRMED' AND a.stage=? AND a.deadline>clock_timestamp())))
""",
                                Boolean.class,
                                event.orderId(),
                                event.branchId(),
                                stage,
                                stage));
            }
            Order order = orders.findById(event.orderId()).orElse(null);
            if (order == null || order.getBranch().getId() != event.branchId()) return false;
            if (event.kind().equals("NEW_ORDER"))
                return order.getOrderStatus() == OrderStatus.CONFIRMED;
            if (order.getOrderStatus() != OrderStatus.CONFIRMED
                    && order.getOrderStatus() != OrderStatus.PREPARING) return false;
            if (order.getOrderStatus() == OrderStatus.CONFIRMED
                    && !Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT "
                                            + com.gokulsweets.restaurant.order.acceptance
                                                    .OrderAcceptance.PREPARATION_ALLOWED
                                            + " FROM orders o WHERE o.id=?",
                                    Boolean.class,
                                    order.getId()))) return false;
            try {
                var plan = schedule(order);
                var now = now();
                return switch (event.kind()) {
                    case "PREPARATION_SOON" ->
                            order.getOrderStatus() == OrderStatus.CONFIRMED
                                    && plan.eligibleAt().equals(event.scheduledAt())
                                    && !now.isBefore(
                                            plan.eligibleAt().minusMinutes(reminderMinutes()))
                                    && now.isBefore(plan.eligibleAt());
                    case "PREPARATION_DUE" ->
                            order.getOrderStatus() == OrderStatus.CONFIRMED
                                    && plan.eligibleAt().equals(event.scheduledAt())
                                    && !now.isBefore(plan.eligibleAt())
                                    && now.isBefore(plan.pickupAt());
                    case "PREPARATION_OVERDUE" ->
                            order.getOrderStatus() == OrderStatus.CONFIRMED
                                    && plan.pickupAt().equals(event.scheduledAt())
                                    && !now.isBefore(plan.pickupAt())
                                    && (properties.isRecurringPreparationReminders()
                                            || now.isBefore(plan.pickupAt().plusDays(1)));
                    case "READY_OVERDUE" ->
                            order.getOrderStatus() == OrderStatus.PREPARING
                                    && plan.pickupAt().equals(event.scheduledAt())
                                    && !now.isBefore(plan.pickupAt())
                                    && (properties.isRecurringPreparationReminders()
                                            || now.isBefore(plan.pickupAt().plusDays(1)));
                    default -> false;
                };
            } catch (IllegalStateException incomplete) {
                return false;
            }
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, StaffOrderAlerts.class, "actionable(Event)");
        }
    }

    /**
     * Returns event information for staff order alerts.
     *
     * @param rs the rs supplied to this method
     * @return the {@code Event} result
     * @throws java.sql.SQLException if the underlying operation fails
     */
    public static Event event(java.sql.ResultSet rs) throws java.sql.SQLException {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(StaffOrderAlerts.class, "event(java.sql.ResultSet)");
        try {
            var scheduled = rs.getTimestamp("scheduled_at");
            String kind = rs.getString("kind");
            var support = rs.getObject("support_case_id", java.util.UUID.class);
            long branchId = rs.getLong("branch_id");
            return new Event(
                    rs.getLong("id"),
                    rs.getLong("order_id"),
                    rs.getString("order_number"),
                    branchId,
                    kind,
                    rs.getString("title"),
                    rs.getString("message"),
                    scheduled == null ? null : scheduled.toLocalDateTime(),
                    rs.getTimestamp("created_at").toInstant(),
                    rs.getObject("enquiry_id", java.util.UUID.class),
                    support != null
                            ? "/admin/support?case="
                                    + support
                                    + (branchId > 0 ? "&branch=" + branchId : "")
                            : kind.startsWith("ACCEPTANCE_")
                                    ? "/admin/order-desk?branch=" + branchId
                                    : rs.getObject("enquiry_id") == null
                                            ? "/admin/orders/"
                                                    + java.net.URLEncoder.encode(
                                                            rs.getString("order_number"),
                                                            java.nio.charset.StandardCharsets.UTF_8)
                                            : "/admin/occasion-enquiries?branch="
                                                    + rs.getLong("branch_id")
                                                    + "&enquiry="
                                                    + rs.getObject("enquiry_id"),
                    rs.getObject("customer_order_number", Long.class));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, StaffOrderAlerts.class, "event(java.sql.ResultSet)");
        }
    }

    /**
     * Returns page information for staff order alerts.
     *
     * @param staffId the staff id supplied to this method
     * @param before the before supplied to this method
     * @return the {@code Page} result
     */
    @Transactional(
            readOnly = true,
            isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Page page(long staffId, Long before) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(StaffOrderAlerts.class, "page(long,Long)");
        try {
            return page(staffId, before, false, "");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, StaffOrderAlerts.class, "page(long,Long)");
        }
    }

    /**
     * Returns page information for staff order alerts.
     *
     * @param staffId the staff id supplied to this method
     * @param before the before supplied to this method
     * @param unreadOnly the unread only supplied to this method
     * @param search the search supplied to this method
     * @return the {@code Page} result
     */
    @Transactional(
            readOnly = true,
            isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public Page page(long staffId, Long before, boolean unreadOnly, String search) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(StaffOrderAlerts.class, "page(long,Long,boolean,String)");
        try {
            String query = search == null ? "" : search.trim();
            if (query.length() > 100)
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST);
            if (before != null && before <= 0)
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST);
            var messages =
                    jdbc.query(
                            """
SELECT e.*, COALESCE(o.order_number,'Request '||LEFT(e.enquiry_id::text,8),
    'Support '||e.support_case_id::text) order_number, o.customer_order_number, r.read_at,
  (SELECT state FROM staff_alert_deliveries d WHERE d.event_id = e.id AND d.staff_id = u.id AND d.channel = 'PUSH' ORDER BY d.id DESC LIMIT 1) push_state,
  (SELECT state FROM staff_alert_deliveries d WHERE d.event_id = e.id AND d.staff_id = u.id AND d.channel = 'EMAIL') email_state
FROM staff_order_alerts e LEFT JOIN orders o ON o.id = e.order_id JOIN staff_users u ON u.id = ?
LEFT JOIN staff_order_alert_reads r ON r.event_id = e.id AND r.staff_id = u.id
WHERE e.environment = ? AND e.id < ? AND (NOT ? OR r.read_at IS NULL)
  AND (? = '' OR strpos(lower(COALESCE(o.order_number,e.enquiry_id::text,e.support_case_id::text) || ' ' || COALESCE(o.customer_order_number::text,'') || ' ' || e.title || ' ' || e.message), lower(?)) > 0) AND
"""
                                    + ELIGIBLE
                                    + " ORDER BY e.id DESC LIMIT 31",
                            (rs, row) -> {
                                var event = event(rs);
                                var read = rs.getTimestamp("read_at");
                                return new Message(
                                        event,
                                        read == null ? null : read.toInstant(),
                                        actionable(event),
                                        rs.getString("push_state"),
                                        rs.getString("email_state"));
                            },
                            staffId,
                            scope(),
                            before == null ? Long.MAX_VALUE : before,
                            unreadOnly,
                            query,
                            query);
            Long unread =
                    jdbc.queryForObject(
                            "SELECT COUNT(DISTINCT COALESCE(e.order_id::text,e.enquiry_id::text,"
                                    + "e.support_case_id::text)) FROM staff_order_alerts e JOIN"
                                    + " staff_users u ON u.id = ? WHERE e.environment = ? AND "
                                    + ELIGIBLE
                                    + " AND NOT EXISTS (SELECT 1 FROM staff_order_alert_reads r"
                                    + " WHERE r.event_id = e.id AND r.staff_id = u.id)",
                            Long.class,
                            staffId,
                            scope());
            return new Page(
                    messages.stream().limit(30).toList(),
                    unread == null ? 0 : unread,
                    messages.size() > 30 ? messages.get(29).event().id() : null,
                    jdbc.queryForObject(
                            "SELECT COALESCE(MAX(e.id),0) FROM staff_order_alerts e JOIN"
                                    + " staff_users u ON u.id=? WHERE e.environment=? AND "
                                    + ELIGIBLE,
                            Long.class,
                            staffId,
                            scope()));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    StaffOrderAlerts.class,
                    "page(long,Long,boolean,String)");
        }
    }

    /**
     * Marks read.
     *
     * @param staffId the staff id
     * @param eventId the event id
     */
    @Transactional
    public void markRead(long staffId, long eventId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(StaffOrderAlerts.class, "markRead(long,long)");
        try {
            // Keep the authorized parent alive until its read record commits. Cleanup skips this
            // lock.
            var allowed =
                    jdbc.queryForList(
                            "SELECT e.id FROM staff_order_alerts e JOIN staff_users u ON u.id = ?"
                                    + " WHERE e.id = ? AND e.environment = ? AND "
                                    + ELIGIBLE
                                    + " FOR KEY SHARE OF e",
                            Long.class,
                            staffId,
                            eventId,
                            scope());
            if (allowed.isEmpty())
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND);
            jdbc.update(
                    "INSERT INTO staff_order_alert_reads(event_id, staff_id) VALUES (?, ?) ON"
                            + " CONFLICT DO NOTHING",
                    eventId,
                    staffId);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, StaffOrderAlerts.class, "markRead(long,long)");
        }
    }

    /**
     * Marks all read.
     *
     * @param staffId the staff id
     * @param throughId the through id
     */
    @Transactional
    public void markAllRead(long staffId, long throughId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(StaffOrderAlerts.class, "markAllRead(long,long)");
        try {
            if (throughId <= 0)
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST);
            // Skip alerts already being cleaned; retain parent locks for every inserted read
            // record.
            jdbc.update(
                    "INSERT INTO staff_order_alert_reads(event_id,staff_id) SELECT e.id,u.id FROM"
                        + " staff_order_alerts e JOIN staff_users u ON u.id=? WHERE e.environment=?"
                        + " AND e.id<=? AND "
                            + ELIGIBLE
                            + " FOR KEY SHARE OF e SKIP LOCKED ON CONFLICT DO NOTHING",
                    staffId,
                    scope(),
                    throughId);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, StaffOrderAlerts.class, "markAllRead(long,long)");
        }
    }

    /**
     * Returns eligible information for staff order alerts.
     *
     * @param eventId the event id supplied to this method
     * @param staffId the staff id supplied to this method
     * @return the {@code boolean} result
     */
    public boolean eligible(long eventId, long staffId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(StaffOrderAlerts.class, "eligible(long,long)");
        try {
            return Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            "SELECT EXISTS (SELECT 1 FROM staff_order_alerts e JOIN staff_users u"
                                    + " ON u.id = ? WHERE e.id = ? AND e.environment = ? AND "
                                    + ELIGIBLE
                                    + ")",
                            Boolean.class,
                            staffId,
                            eventId,
                            scope()));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, StaffOrderAlerts.class, "eligible(long,long)");
        }
    }
}
