package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.customer.notification.CustomerNotificationInbox;
import com.gokulsweets.restaurant.kot.service.KotService;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.repository.OrderRepository;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.PermissionName;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/** Branch-scoped support, checkout controls and manually reconciled partner bookings. */
@Service
@RequiredArgsConstructor
public class DeliveryOperations {
    private final JdbcTemplate jdbc;
    private final StaffAuthorizationService staff;
    private final EnhancementProperties flags;
    private final CustomerNotificationInbox notifications;
    private final DeliveryCompletionEffects deliveryCompletion;
    private final OrderRepository ordersRepository;
    private final KotService kotService;

    @Value("${gokul.delivery.trips.max-ready-hold-minutes:10}")
    private int holdMinutes = 10;

    /** An earlier partner return does not waive the maximum kitchen-ready hold at handover. */
    static final String EXPIRED_RETURN =
            """
            o.order_status='READY_FOR_DELIVERY'
            AND (COALESCE(o.delivery_ready_at,o.updated_at) AT TIME ZONE 'Asia/Kolkata')
                + make_interval(mins => ?) <= clock_timestamp()
            AND EXISTS(SELECT 1 FROM delivery_operations_audit a
                WHERE a.order_id=o.id AND a.action='PARTNER_RETURNED')
            """;

    /** Order is still part of a live rider trip or a single rider handover. */
    private static final String RIDER_CUSTODY =
            """
EXISTS(SELECT 1 FROM delivery_trip_stops s JOIN delivery_trips t ON t.id=s.trip_id
WHERE s.order_id=? AND t.state IN ('OFFERED','ACCEPTED','IN_PROGRESS') AND (s.active OR t.pending_revision))
OR EXISTS(SELECT 1 FROM delivery_pilot_assignments WHERE order_id=? AND state IN ('ASSIGNED','DISPATCHED'))
""";

    /** A support case with its operational owner and the time ageing started. */
    public record Case(
            long orderId, String orderNumber, String kind, String owner, OffsetDateTime since) {}

    /** New delivery checkout control for one branch. */
    public record Pause(boolean paused, String reason) {}

    /** Immutable audit row. */
    public record Event(String action, String reason, String actor, OffsetDateTime at) {}

    /** Current fallback state plus the stable reference for reconciling a lost reply. */
    public record Booking(long orderId, UUID key, String reference, String state) {}

    /** Dashboard snapshot for one authorized branch. */
    public record Snapshot(
            Pause checkout,
            List<Case> cases,
            List<Booking> bookings,
            List<Event> audit,
            Map<Long, String> bookingOrderNumbers,
            boolean pilotEnabled) {}

    /** Active booking with its branch-visible order number for recovery during a rollback. */
    private record BookingRow(Booking booking, String orderNumber) {}

    /** Updates a manually recorded booking against the active booking the operator reviewed. */
    public record BookingCommand(
            UUID key, String reference, String state, String reason, Booking expectedBooking) {}

    /** Minimal order details needed to request a remake from the dispatch desk. */
    public record ExpiredReturn(long orderId, String orderNumber) {}

    /** A bounded branch list with an optional cursor for additional expired returns. */
    public record ExpiredReturns(List<ExpiredReturn> orders, Long next) {}

    /**
     * Searches every expired returned parcel in the authorized branch independently of dashboard
     * cases.
     */
    @Transactional(readOnly = true)
    public ExpiredReturns expiredReturns(long branch, String query, long after) {
        final long started =
                MethodTiming.start(DeliveryOperations.class, "expiredReturns(long,String,long)");
        try {
            authorize(branch, PermissionName.ORDER_VIEW, false);
            String search = query == null ? "" : query.trim().toLowerCase(java.util.Locale.ROOT);
            if (search.length() > 50 || after < 0) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Check the order number or page.");
            }
            var matches =
                    jdbc.query(
                            """
SELECT o.id,o.order_number FROM orders o
WHERE o.branch_id=? AND o.fulfillment_type='DELIVERY' AND o.id>?
    AND (strpos(lower(o.order_number),?)>0 OR strpos(o.customer_order_number::text,?)>0) AND
"""
                                    + EXPIRED_RETURN
                                    + " ORDER BY o.id LIMIT 26",
                            (rs, row) -> new ExpiredReturn(rs.getLong(1), rs.getString(2)),
                            branch,
                            after,
                            search,
                            search,
                            Math.max(2, Math.min(60, holdMinutes)));
            if (matches.size() <= 25) return new ExpiredReturns(matches, null);
            var visible = matches.subList(0, 25);
            return new ExpiredReturns(visible, visible.getLast().orderId());
        } finally {
            MethodTiming.finish(
                    started, DeliveryOperations.class, "expiredReturns(long,String,long)");
        }
    }

    /** Reads a branch's open exceptions, checkout control and recent audit without customer PII. */
    @Transactional(readOnly = true)
    public Snapshot snapshot(long branch) {
        final long started = MethodTiming.start(DeliveryOperations.class, "snapshot(long)");
        try {
            authorize(branch, PermissionName.ORDER_VIEW, false);
            var pauses =
                    jdbc.query(
                            "SELECT paused,reason FROM delivery_checkout_pauses WHERE branch_id=?",
                            (rs, i) -> new Pause(rs.getBoolean(1), rs.getString(2)),
                            branch);
            var cases =
                    jdbc.query(
                            """
WITH branch_orders AS (
    SELECT id,order_number,order_status,updated_at
    FROM orders WHERE branch_id=? AND fulfillment_type='DELIVERY'
), attention AS (
    SELECT o.id,o.order_number,'STAFF_RESPONSE' AS kind,pa.manager_id AS owner,pa.deadline AS since
    FROM branch_orders o JOIN paid_order_acceptance pa ON pa.order_id=o.id
    WHERE (pa.state='PENDING' AND pa.deadline<=clock_timestamp())
       OR (pa.state='TIMED_OUT' AND pa.reconciled_at IS NULL)
    UNION ALL
    SELECT o.id,o.order_number,'NO_RIDER',s.duty_lead_id,o.updated_at AT TIME ZONE 'Asia/Kolkata'
    FROM branch_orders o LEFT JOIN branch_order_acceptance_settings s ON s.branch_id=?
    WHERE o.order_status='READY_FOR_DELIVERY'
      AND NOT EXISTS (SELECT 1 FROM delivery_pilot_assignments a WHERE a.order_id=o.id AND a.state='ASSIGNED')
      AND NOT EXISTS (SELECT 1 FROM delivery_partner_fallback f WHERE f.order_id=o.id AND f.state='CONFIRMED')
    UNION ALL
    SELECT o.id,o.order_number,'CUSTODY',s.duty_lead_id,e.occurred_at AT TIME ZONE 'UTC'
    FROM branch_orders o LEFT JOIN branch_order_acceptance_settings s ON s.branch_id=?
    JOIN LATERAL (SELECT occurred_at FROM delivery_dispatch_exceptions e
                 WHERE e.order_id=o.id ORDER BY id DESC LIMIT 1) e ON true
    WHERE o.order_status='OUT_FOR_DELIVERY'
    UNION ALL
    SELECT o.id,o.order_number,'PARTNER_UNCERTAIN',f.updated_by,f.updated_at
    FROM branch_orders o JOIN delivery_partner_fallback f ON f.order_id=o.id
    WHERE f.state='UNCERTAIN' AND o.order_status IN ('READY_FOR_DELIVERY','OUT_FOR_DELIVERY')
    UNION ALL
    SELECT o.id,o.order_number,'REFUND',s.manager_id,
           min(coalesce(p.refund_requested_at,p.created_at)) AT TIME ZONE 'Asia/Kolkata'
    FROM branch_orders o JOIN payments p ON p.order_id=o.id
    LEFT JOIN branch_order_acceptance_settings s ON s.branch_id=?
    WHERE p.payment_status IN ('REFUND_PENDING','REFUND_FAILED')
    GROUP BY o.id,o.order_number,s.manager_id
)
SELECT a.id,a.order_number,a.kind,staff.full_name,a.since FROM attention a
LEFT JOIN staff_users staff ON staff.id=a.owner ORDER BY a.since,a.id,a.kind LIMIT 100
""",
                            (rs, i) ->
                                    new Case(
                                            rs.getLong(1),
                                            rs.getString(2),
                                            rs.getString(3),
                                            rs.getString(4),
                                            rs.getObject(5, OffsetDateTime.class)),
                            branch,
                            branch,
                            branch,
                            branch);
            var bookings =
                    jdbc.query(
                            """
SELECT f.order_id,f.booking_key,f.reference,f.state,o.order_number
FROM delivery_partner_fallback f JOIN orders o ON o.id=f.order_id
WHERE o.branch_id=? AND o.order_status IN ('READY_FOR_DELIVERY','OUT_FOR_DELIVERY')
  AND f.state IN ('UNCERTAIN','CONFIRMED','COLLECTED')
ORDER BY f.updated_at DESC,f.order_id
""",
                            (rs, i) ->
                                    new BookingRow(
                                            new Booking(
                                                    rs.getLong(1),
                                                    rs.getObject(2, UUID.class),
                                                    rs.getString(3),
                                                    rs.getString(4)),
                                            rs.getString(5)),
                            branch);
            var audit =
                    jdbc.query(
                            """
SELECT action,reason,actor,occurred_at FROM (
    (SELECT a.action,a.reason,s.full_name AS actor,a.occurred_at FROM delivery_operations_audit a
     JOIN staff_users s ON s.id=a.actor_id WHERE a.branch_id=? ORDER BY a.id DESC LIMIT 25)
    UNION ALL
    (SELECT CASE WHEN e.state='DISPATCHED' THEN 'CUSTODY_COLLECTED' ELSE 'CUSTODY_DELIVERED' END,
            o.order_number,r.display_name,e.recorded_at
     FROM delivery_custody_events e JOIN orders o ON o.id=e.order_id
     JOIN delivery_pilot_riders r ON r.id=e.rider_id
     WHERE o.branch_id=? ORDER BY e.recorded_at DESC LIMIT 25)
) activity ORDER BY occurred_at DESC LIMIT 25
""",
                            (rs, i) ->
                                    new Event(
                                            rs.getString(1),
                                            rs.getString(2),
                                            rs.getString(3),
                                            rs.getObject(4, OffsetDateTime.class)),
                            branch,
                            branch);
            return new Snapshot(
                    pauses.isEmpty() ? new Pause(false, "") : pauses.getFirst(),
                    cases,
                    bookings.stream().map(BookingRow::booking).toList(),
                    audit,
                    bookings.stream()
                            .collect(
                                    Collectors.toMap(
                                            row -> row.booking().orderId(),
                                            BookingRow::orderNumber)),
                    flags.isDeliveryDispatchPilot());
        } finally {
            MethodTiming.finish(started, DeliveryOperations.class, "snapshot(long)");
        }
    }

    /** Pauses only new delivery checkout and records the branch manager's reason. */
    @Transactional
    public void changePause(long branch, Pause input) {
        final long started =
                MethodTiming.start(DeliveryOperations.class, "changePause(long,Pause)");
        try {
            authorize(branch, PermissionName.BRANCH_MANAGE, input.paused());
            String reason = reason(input.reason());
            long actor = staff.getCurrentStaff().getId();
            // A hold takes a shared lock on this row before its final capacity quote.
            jdbc.queryForObject(
                    "SELECT id FROM branches WHERE id=? FOR NO KEY UPDATE", Long.class, branch);
            int changed =
                    jdbc.update(
                            """
INSERT INTO delivery_checkout_pauses(branch_id,paused,reason,updated_by) VALUES (?,?,?,?)
ON CONFLICT(branch_id) DO UPDATE SET paused=excluded.paused,reason=excluded.reason,
    updated_by=excluded.updated_by,updated_at=clock_timestamp()
WHERE delivery_checkout_pauses.paused IS DISTINCT FROM excluded.paused
   OR delivery_checkout_pauses.reason IS DISTINCT FROM excluded.reason
""",
                            branch,
                            input.paused(),
                            reason,
                            actor);
            if (changed == 1)
                audit(
                        branch,
                        null,
                        actor,
                        input.paused() ? "CHECKOUT_PAUSED" : "CHECKOUT_RESUMED",
                        reason);
        } finally {
            MethodTiming.finish(started, DeliveryOperations.class, "changePause(long,Pause)");
        }
    }

    /**
     * Reconciles a booking under the order lock. Each new booking claims its key for the lifetime
     * of the order. Verified pickup and delivery advance the order and audit the partner without
     * attributing custody to a roster rider. Pickup requires a confirmed booking, and completion
     * requires the same booking to hold custody and the delivery window to have opened. A verified
     * return preserves the kitchen-ready time and sends an expired parcel for fresh preparation. A
     * new decision must match the active booking reviewed by the operator. An exact retry of the
     * current result returns that result without another audit entry.
     */
    @Transactional
    public Booking recordBooking(long branch, long order, BookingCommand input) {
        final long started =
                MethodTiming.start(
                        DeliveryOperations.class, "recordBooking(long,long,BookingCommand)");
        try {
            String state = input.state();
            boolean collected = "COLLECTED".equals(state);
            boolean delivered = "DELIVERED".equals(state);
            boolean returned = "RETURNED".equals(state);
            authorize(
                    branch,
                    (delivered || returned)
                            ? PermissionName.ORDER_CONFIRM_DELIVERY
                            : PermissionName.ORDER_DISPATCH_DELIVERY,
                    "UNCERTAIN".equals(state)
                            || ("CONFIRMED".equals(state) && input.expectedBooking() == null));
            if (delivered || returned) staff.requirePermission(PermissionName.BRANCH_MANAGE);
            String reason = reason(input.reason());
            String reference = input.reference() == null ? null : input.reference().trim();
            if (reference != null && reference.isEmpty()) reference = null;
            if (input.key() == null
                    || state == null
                    || !List.of(
                                    "UNCERTAIN",
                                    "CONFIRMED",
                                    "RELEASED",
                                    "COLLECTED",
                                    "DELIVERED",
                                    "RETURNED")
                            .contains(state)
                    || (("CONFIRMED".equals(state) || collected || delivered || returned)
                            && reference == null)
                    || (reference != null && reference.length() > 100)) {
                throw new IllegalArgumentException(
                        "Enter a valid booking state and partner reference.");
            }
            var orders =
                    jdbc.queryForList(
                            """
SELECT order_status FROM orders WHERE id=? AND branch_id=? AND fulfillment_type='DELIVERY' FOR UPDATE
""",
                            String.class,
                            order,
                            branch);
            if (orders.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            var known =
                    jdbc.query(
                            "SELECT booking_key,reference,state FROM delivery_partner_fallback"
                                    + " WHERE order_id=?",
                            (rs, i) ->
                                    new Booking(
                                            order,
                                            rs.getObject(1, UUID.class),
                                            rs.getString(2),
                                            rs.getString(3)),
                            order);
            var next = new Booking(order, input.key(), reference, state);
            if (!known.isEmpty() && known.getFirst().equals(next)) return next;
            var previous = known.isEmpty() ? null : known.getFirst();
            Booking active =
                    previous != null && !List.of("RELEASED", "RETURNED").contains(previous.state())
                            ? previous
                            : null;
            if (!Objects.equals(active, input.expectedBooking())) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "The booking changed. Review it before trying again.");
            }
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject("SELECT " + RIDER_CUSTODY, Boolean.class, order, order))) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Resolve the rider assignment before recording a partner booking.");
            }
            if ((collected || "CONFIRMED".equals(state) || "UNCERTAIN".equals(state))
                    && Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS(SELECT 1 FROM orders o WHERE o.id=? AND "
                                            + EXPIRED_RETURN
                                            + ")",
                                    Boolean.class,
                                    order,
                                    Math.max(2, Math.min(60, holdMinutes))))) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Send this returned parcel to the kitchen for fresh preparation.");
            }
            String expectedStatus =
                    delivered || returned ? "OUT_FOR_DELIVERY" : "READY_FOR_DELIVERY";
            if (!expectedStatus.equals(orders.getFirst())) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Resolve custody before changing the partner booking.");
            }
            if (collected || delivered || returned) {
                String expectedBooking = collected ? "CONFIRMED" : "COLLECTED";
                if (previous == null
                        || !expectedBooking.equals(previous.state())
                        || !previous.key().equals(next.key())
                        || !previous.reference().equals(reference)) {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "Verify custody against the current partner reference.");
                }
                if (delivered
                        && !Boolean.TRUE.equals(
                                jdbc.queryForObject(
                                        """
SELECT EXISTS(SELECT 1 FROM orders o JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id
WHERE o.id=? AND (w.service_date+COALESCE(o.delivery_promise_start,w.starts_at)) AT TIME ZONE 'Asia/Kolkata'<=clock_timestamp())
""",
                                        Boolean.class,
                                        order))) {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT, "Delivery window has not started.");
                }
            } else if (previous != null) {
                if (active != null
                        && (!previous.key().equals(next.key())
                                || ("CONFIRMED".equals(previous.state())
                                        && !"RELEASED".equals(state))
                                || (previous.reference() != null
                                        && !"RELEASED".equals(state)
                                        && !previous.reference().equals(reference)))) {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT, "Resolve the existing partner booking first.");
                }
                if (active == null
                        && (previous.key().equals(next.key()) || "RELEASED".equals(state))) {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT, "This partner booking has already been released.");
                }
            } else if ("RELEASED".equals(state)) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "There is no recorded booking to release.");
            }
            if (previous == null || !previous.key().equals(next.key())) {
                int claimed =
                        jdbc.update(
                                """
INSERT INTO delivery_partner_booking_keys(booking_key,order_id) VALUES (?,?)
ON CONFLICT(booking_key) DO NOTHING
""",
                                next.key(),
                                order);
                if (claimed == 0) {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT, "That partner booking key was already used.");
                }
            }
            long actor = staff.getCurrentStaff().getId();
            try {
                jdbc.update(
                        """
INSERT INTO delivery_partner_fallback(order_id,booking_key,reference,state,updated_by) VALUES (?,?,?,?,?)
ON CONFLICT(order_id) DO UPDATE SET booking_key=excluded.booking_key,reference=excluded.reference,
    state=excluded.state,updated_by=excluded.updated_by,updated_at=clock_timestamp()
""",
                        order,
                        next.key(),
                        next.reference(),
                        next.state(),
                        actor);
            } catch (org.springframework.dao.DuplicateKeyException duplicate) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "That partner booking is already recorded.");
            }
            long attempt = audit(branch, order, actor, "PARTNER_" + state, reason);
            if (collected || delivered || returned) {
                if (returned) {
                    String returnStatus =
                            jdbc.queryForObject(
                                    """
UPDATE orders
SET order_status=CASE
    WHEN (COALESCE(delivery_ready_at,created_at) AT TIME ZONE 'Asia/Kolkata')
           + make_interval(mins => ?) > clock_timestamp()
    THEN 'READY_FOR_DELIVERY' ELSE 'PREPARING' END,
    delivery_ready_at=COALESCE(delivery_ready_at,created_at),
    updated_at=CURRENT_TIMESTAMP
WHERE id=?
RETURNING order_status
""",
                                    String.class,
                                    Math.max(2, Math.min(60, holdMinutes)),
                                    order);
                    if ("PREPARING".equals(returnStatus)) queueFreshPreparation(order, attempt);
                    notifications.correction(
                            order,
                            next.key(),
                            "Your order returned to the branch",
                            "The branch received your order and is arranging the next step.");
                } else {
                    jdbc.update(
                            """
UPDATE orders SET order_status=?,updated_at=CURRENT_TIMESTAMP,
    delivery_ready_at=CASE WHEN ? THEN COALESCE(delivery_ready_at,updated_at) ELSE delivery_ready_at END
WHERE id=?
""",
                            collected ? "OUT_FOR_DELIVERY" : "DELIVERED",
                            collected,
                            order);
                }
                if (collected) {
                    notifications.orderReady(order);
                } else if (delivered) {
                    String orderNumber =
                            jdbc.queryForObject(
                                    "SELECT order_number FROM orders WHERE id=?",
                                    String.class,
                                    order);
                    deliveryCompletion.finish(order, orderNumber, "STAFF:" + actor);
                }
            }
            return next;
        } finally {
            MethodTiming.finish(
                    started, DeliveryOperations.class, "recordBooking(long,long,BookingCommand)");
        }
    }

    /** Returns an aged branch-held parcel to the kitchen after all courier claims are released. */
    @Transactional
    public void reprepare(long branch, long order, String detail) {
        final long started =
                MethodTiming.start(DeliveryOperations.class, "reprepare(long,long,String)");
        try {
            authorize(branch, PermissionName.ORDER_START_PREPARATION, false);
            String explanation = reason(detail);
            if (jdbc.queryForList(
                            "SELECT id FROM orders WHERE id=? AND branch_id=? FOR UPDATE",
                            Long.class,
                            order,
                            branch)
                    .isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            "SELECT "
                                    + RIDER_CUSTODY
                                    + """
OR EXISTS (SELECT 1 FROM delivery_partner_fallback
    WHERE order_id=? AND state IN ('UNCERTAIN','CONFIRMED','COLLECTED'))
""",
                            Boolean.class,
                            order,
                            order,
                            order))) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Release the rider or partner booking before restarting preparation.");
            }
            int changed =
                    jdbc.update(
                            """
UPDATE orders o SET order_status='PREPARING',updated_at=CURRENT_TIMESTAMP
WHERE o.id=? AND o.branch_id=? AND o.fulfillment_type='DELIVERY' AND
"""
                                    + EXPIRED_RETURN,
                            order,
                            branch,
                            Math.max(2, Math.min(60, holdMinutes)));
            if (changed != 1) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Only a returned parcel past its ready-hold limit can be sent back to the"
                                + " kitchen.");
            }
            long attempt =
                    audit(
                            branch,
                            order,
                            staff.getCurrentStaff().getId(),
                            "PARTNER_REPREPARE",
                            explanation);
            queueFreshPreparation(order, attempt);
        } finally {
            MethodTiming.finish(started, DeliveryOperations.class, "reprepare(long,long,String)");
        }
    }

    /** Loads the freshly changed order and queues its remake in the same locked transaction. */
    private void queueFreshPreparation(long order, long attempt) {
        final long started =
                MethodTiming.start(DeliveryOperations.class, "queueFreshPreparation(long,long)");
        try {
            String number =
                    jdbc.queryForObject(
                            "UPDATE orders SET delivery_preparation_audit_id=? WHERE id=?"
                                    + " RETURNING order_number",
                            String.class,
                            attempt,
                            order);
            var preparing = ordersRepository.findDetailedByOrderNumber(number).orElseThrow();
            kotService.queueFreshPreparation(preparing, attempt);
        } finally {
            MethodTiming.finish(
                    started, DeliveryOperations.class, "queueFreshPreparation(long,long)");
        }
    }

    /**
     * Checks branch and operation permissions. Rollback closes new bookings and pauses while
     * allowing existing state to be reconciled.
     */
    private void authorize(long branch, PermissionName permission, boolean requirePilot) {
        final long started =
                MethodTiming.start(
                        DeliveryOperations.class, "authorize(long,PermissionName,boolean)");
        try {
            if (requirePilot && !flags.isDeliveryDispatchPilot())
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            staff.requirePermission(permission);
            staff.requireBranchAccess(branch);
        } finally {
            MethodTiming.finish(
                    started, DeliveryOperations.class, "authorize(long,PermissionName,boolean)");
        }
    }

    /** Validates a short reason suitable for the operator audit. */
    private static String reason(String value) {
        final long started = MethodTiming.start(DeliveryOperations.class, "reason(String)");
        try {
            if (value == null || value.isBlank() || value.trim().length() > 240) {
                throw new IllegalArgumentException("Enter a reason of up to 240 characters.");
            }
            return value.trim();
        } finally {
            MethodTiming.finish(started, DeliveryOperations.class, "reason(String)");
        }
    }

    /** Appends a branch audit row inside the caller's transaction. */
    private long audit(long branch, Long order, long actor, String action, String reason) {
        final long started =
                MethodTiming.start(DeliveryOperations.class, "audit(long,Long,long,String,String)");
        try {
            return jdbc.queryForObject(
                    "INSERT INTO"
                        + " delivery_operations_audit(branch_id,order_id,actor_id,action,reason)"
                        + " VALUES (?,?,?,?,?) RETURNING id",
                    Long.class,
                    branch,
                    order,
                    actor,
                    action,
                    reason);
        } finally {
            MethodTiming.finish(
                    started, DeliveryOperations.class, "audit(long,Long,long,String,String)");
        }
    }
}
