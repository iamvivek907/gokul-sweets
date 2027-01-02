package com.gokulsweets.restaurant.order.acceptance;

import com.gokulsweets.restaurant.customer.notification.CustomerNotificationInbox;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.correction.OrderCorrectionService;
import com.gokulsweets.restaurant.order.repository.OrderRepository;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.security.StaffDeviceSessions;
import com.gokulsweets.restaurant.staff.PermissionName;
import com.gokulsweets.restaurant.staff.notification.StaffOrderAlerts;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** Records branch acceptance independently of the payment and kitchen state machines. */
@Service
@RequiredArgsConstructor
public class OrderAcceptance {

    /** SQL predicate for preparation queries whose order relation is aliased as {@code o}. */
    public static final String PREPARATION_ALLOWED =
            "NOT EXISTS (SELECT 1 FROM paid_order_acceptance a"
                    + " WHERE a.order_id=o.id AND a.state<>'ACCEPTED')";

    private final JdbcTemplate jdbc;
    private final OrderRepository orders;
    private final StaffAuthorizationService authorization;
    private final StaffDeviceSessions devices;
    private final OrderCorrectionService corrections;
    private final StaffOrderAlerts alerts;
    private final CustomerNotificationInbox customerNotifications;

    @Value("${gokul.order-acceptance.enabled:false}")
    private boolean enabled;

    /**
     * Branch rosters apply only to future captured orders.
     *
     * @param enabled enrolls newly captured orders
     * @param deadlineSeconds response window
     * @param dutyLeadId first contact
     * @param backupId second contact
     * @param managerId final escalation contact
     */
    public record Policy(
            boolean enabled, int deadlineSeconds, long dutyLeadId, long backupId, long managerId) {}

    /** Eligible roster member for the currently managed branch. */
    public record RosterMember(long id, String name, boolean manager) {}

    /** Branch pause and, for configuration administrators, policy and roster choices. */
    public record Settings(
            boolean available,
            Policy policy,
            boolean paused,
            List<RosterMember> roster,
            UUID pauseToken,
            OffsetDateTime lastTimeoutAt) {}

    /**
     * Loads the branch pause for assigned managers and the full policy for configuration
     * administrators.
     *
     * @param branchId branch administered by the current staff member
     * @return current configuration and roster choices
     */
    @Transactional(readOnly = true)
    public Settings settings(long branchId) {
        final long started = MethodTiming.start(OrderAcceptance.class, "settings(long)");
        try {
            authorization.requireBranchAccess(branchId);
            boolean manager = "MANAGER".equals(authorization.getCurrentStaff().getRole().getName());
            if (!manager) authorization.requirePermission(PermissionName.BRANCH_MANAGE);
            var stored =
                    jdbc.query(
                            """
SELECT enabled,deadline_seconds,duty_lead_id,backup_id,manager_id,paused_at,pause_token
FROM branch_order_acceptance_settings WHERE branch_id=?
""",
                            (rs, row) ->
                                    new Settings(
                                            enabled,
                                            new Policy(
                                                    rs.getBoolean(1),
                                                    rs.getInt(2),
                                                    rs.getLong(3),
                                                    rs.getLong(4),
                                                    rs.getLong(5)),
                                            rs.getTimestamp(6) != null,
                                            List.of(),
                                            rs.getObject(7, UUID.class),
                                            rs.getObject(6, OffsetDateTime.class)),
                            branchId);
            boolean paused = !stored.isEmpty() && stored.getFirst().paused();
            UUID pauseToken = paused ? stored.getFirst().pauseToken() : null;
            OffsetDateTime lastTimeoutAt = paused ? stored.getFirst().lastTimeoutAt() : null;
            if (manager || (!enabled && !paused))
                return new Settings(false, null, paused, List.of(), pauseToken, lastTimeoutAt);
            var roster =
                    jdbc.query(
                            """
SELECT u.id,u.full_name,r.name IN ('MANAGER','OWNER_ADMIN') AS manager
FROM staff_users u JOIN roles r ON r.id=u.role_id
WHERE u.active AND (r.name='OWNER_ADMIN' OR EXISTS(
      SELECT 1 FROM staff_branch_access s WHERE s.staff_user_id=u.id AND s.branch_id=?))
   AND EXISTS(SELECT 1 FROM role_permissions rp JOIN permissions p ON p.id=rp.permission_id
      WHERE rp.role_id=u.role_id AND p.name='ORDER_START_PREPARATION')
ORDER BY u.full_name,u.id
""",
                            (rs, row) ->
                                    new RosterMember(
                                            rs.getLong(1), rs.getString(2), rs.getBoolean(3)),
                            branchId);
            return new Settings(
                    enabled,
                    stored.isEmpty() ? null : stored.getFirst().policy(),
                    paused,
                    roster,
                    pauseToken,
                    lastTimeoutAt);
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "settings(long)");
        }
    }

    /**
     * Branch desk representation of an order acceptance record.
     *
     * @param orderNumber public order reference
     * @param state current decision
     * @param deadline database-clock deadline
     * @param stage escalation phase
     * @param handler recorded decision maker
     */
    public record Decision(
            String orderNumber,
            String state,
            OffsetDateTime deadline,
            int stage,
            String handler,
            List<UUID> resolvedNotificationIds) {
        public Decision(
                String orderNumber,
                String state,
                OffsetDateTime deadline,
                int stage,
                String handler) {
            this(orderNumber, state, deadline, stage, handler, List.of());
        }
    }

    /** Label and quantity shown to branch staff before accepting or packing an order. */
    public record DeviceItem(String name, int quantity) {}

    /** Operational order detail without customer contact or address information. */
    public record DeviceOrder(
            String number,
            String status,
            String fulfillment,
            java.math.BigDecimal total,
            boolean paid,
            String prepareBy,
            String window,
            List<DeviceItem> items) {}

    /** Loads order details on demand, within the branch bound to the current device credential. */
    @Transactional(readOnly = true)
    public DeviceOrder deviceOrder(String bearer, String number) {
        final long started =
                MethodTiming.start(OrderAcceptance.class, "deviceOrder(String,String)");
        try {
            var device = devices.verify(bearer);
            return jdbc
                    .query(
                            """
SELECT o.id,o.order_number,o.order_status,o.fulfillment_type,o.total_amount,
       EXISTS(SELECT 1 FROM payments p WHERE p.order_id=o.id AND p.payment_status='PAID') AS paid,
       to_char(o.estimated_ready_at,'DD Mon HH24:MI') AS prepare_by,
       left(COALESCE(o.delivery_promise_start,w.starts_at)::text,5)||'–'||left(COALESCE(o.delivery_promise_end,w.ends_at)::text,5) AS customer_window
FROM orders o LEFT JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id
WHERE o.branch_id=? AND o.order_number=?
  AND EXISTS(SELECT 1 FROM payments p WHERE p.order_id=o.id AND p.payment_status='PAID')
""",
                            (rs, row) ->
                                    new DeviceOrder(
                                            rs.getString("order_number"),
                                            rs.getString("order_status"),
                                            rs.getString("fulfillment_type"),
                                            rs.getBigDecimal("total_amount"),
                                            rs.getBoolean("paid"),
                                            rs.getString("prepare_by"),
                                            rs.getString("customer_window"),
                                            jdbc.query(
                                                    "SELECT product_name,quantity FROM order_items"
                                                            + " WHERE order_id=? ORDER BY id",
                                                    (item, position) ->
                                                            new DeviceItem(
                                                                    item.getString(1),
                                                                    item.getInt(2)),
                                                    rs.getLong("id"))),
                            device.branchId(),
                            number)
                    .stream()
                    .findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "deviceOrder(String,String)");
        }
    }

    /**
     * A version-one mobile queue with its server-assigned branch.
     *
     * @param branchId branch bound to the device credential
     * @param orders one page of decisions without customer contact details
     * @param page current zero-based page
     * @param total orders matching the current search
     * @param revision cursor for the next page, or null on the last page
     * @param restarted whether an invalid or missing cursor required restarting
     * @param summaries packing counts and totals for orders on this page
     */
    public record DeviceQueue(
            long branchId,
            List<Decision> orders,
            int page,
            long total,
            String revision,
            boolean restarted,
            java.util.Map<String, DeviceSummary> summaries,
            List<UUID> resolvedNotificationIds) {}

    /** Concise packing data shown on a branch queue row. */
    public record DeviceSummary(String fulfillment, java.math.BigDecimal total, long items) {}

    /** Queue entry with its immutable tie-breaker for pagination. */
    private record QueueRow(Decision decision, long orderId, DeviceSummary summary) {}

    private static final int DEVICE_QUEUE_PAGE_SIZE = 25;

    /**
     * Staff decision within the current response window.
     *
     * @param action ACCEPT or DECLINE
     * @param reason required for a decline
     */
    public record Command(String action, String reason) {}

    /**
     * Saves future enrollment after validating role and branch membership.
     *
     * @param branchId branch administered by the current staff member
     * @param policy new roster and deadline
     */
    @Transactional
    public void configure(long branchId, Policy policy) {
        final long started = MethodTiming.start(OrderAcceptance.class, "configure(long,Policy)");
        try {
            authorization.requireBranchAccess(branchId);
            authorization.requirePermission(PermissionName.BRANCH_MANAGE);
            if (policy == null
                    || policy.deadlineSeconds() < 180
                    || policy.deadlineSeconds() > 900) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Choose a deadline of 180–900 seconds.");
            }
            if (policy.dutyLeadId() == policy.backupId()
                    || policy.dutyLeadId() == policy.managerId()
                    || policy.backupId() == policy.managerId()) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Choose three distinct staff members.");
            }
            Integer eligible =
                    jdbc.queryForObject(
                            """
SELECT count(*) FROM staff_users u
JOIN roles r ON r.id=u.role_id
WHERE u.active AND u.id IN (?,?,?) AND
  EXISTS(SELECT 1 FROM role_permissions rp JOIN permissions p ON p.id=rp.permission_id
      WHERE rp.role_id=u.role_id AND p.name='ORDER_START_PREPARATION') AND
  (u.id<>? OR r.name IN ('MANAGER','OWNER_ADMIN')) AND
  (r.name='OWNER_ADMIN' OR EXISTS(
      SELECT 1 FROM staff_branch_access s
      WHERE s.staff_user_id=u.id AND s.branch_id=?))
""",
                            Integer.class,
                            policy.dutyLeadId(),
                            policy.backupId(),
                            policy.managerId(),
                            policy.managerId(),
                            branchId);
            if (eligible == null || eligible != 3) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Choose active staff assigned to this branch.");
            }
            jdbc.update(
                    """
                    INSERT INTO branch_order_acceptance_settings
                        (branch_id,enabled,deadline_seconds,duty_lead_id,backup_id,manager_id)
                    VALUES (?,?,?,?,?,?)
                    ON CONFLICT(branch_id) DO UPDATE SET enabled=excluded.enabled,
                        deadline_seconds=excluded.deadline_seconds,
                        duty_lead_id=excluded.duty_lead_id,backup_id=excluded.backup_id,
                        manager_id=excluded.manager_id
                    """,
                    branchId,
                    policy.enabled(),
                    policy.deadlineSeconds(),
                    policy.dutyLeadId(),
                    policy.backupId(),
                    policy.managerId());
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "configure(long,Policy)");
        }
    }

    /**
     * Enrolls one confirmed order in the same transaction that verified its provider payment.
     *
     * @param paymentId authoritative captured payment
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void enroll(long paymentId) {
        final long started = MethodTiming.start(OrderAcceptance.class, "enroll(long)");
        try {
            if (!enabled) return;
            jdbc.update(
                    """
INSERT INTO paid_order_acceptance
   (order_id,branch_id,opened_at,deadline,next_action_at,duty_lead_id,backup_id,manager_id)
SELECT o.id,o.branch_id,t.now,t.now + s.deadline_seconds * interval '1 second',
       t.now + (s.deadline_seconds / 3) * interval '1 second',
       s.duty_lead_id,s.backup_id,s.manager_id
FROM payments p JOIN orders o ON p.order_id=o.id
JOIN branch_order_acceptance_settings s ON s.branch_id=o.branch_id
CROSS JOIN (SELECT clock_timestamp() AS now) t
WHERE p.id=? AND p.payment_status='PAID' AND o.order_status='CONFIRMED' AND s.enabled
ON CONFLICT(order_id) DO NOTHING
""",
                    paymentId);
            jdbc.update(
                    """
                    INSERT INTO paid_order_acceptance_escalations(order_id,stage,target_staff_id)
                    SELECT a.order_id,0,a.duty_lead_id FROM paid_order_acceptance a
                    JOIN payments p ON p.order_id=a.order_id WHERE p.id=?
                    ON CONFLICT(order_id,stage) DO NOTHING
                    """,
                    paymentId);
            publishAlertsForPayment(paymentId);
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "enroll(long)");
        }
    }

    /**
     * Rejects kitchen start while an enrolled order still needs a branch decision.
     *
     * @param orderId order about to enter preparation
     * @return whether the order is legacy or accepted
     */
    public boolean allowsPreparation(long orderId) {
        final long started = MethodTiming.start(OrderAcceptance.class, "allowsPreparation(long)");
        try {
            return Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            "SELECT NOT EXISTS (SELECT 1 FROM paid_order_acceptance"
                                    + " WHERE order_id=? AND state<>'ACCEPTED')",
                            Boolean.class,
                            orderId));
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "allowsPreparation(long)");
        }
    }

    /**
     * Loads the urgent orders and recently acknowledged decisions the caller may see.
     *
     * @param branchId requested branch
     * @return up to 50 currently confirmed orders in decision order
     */
    @Transactional(readOnly = true)
    public List<Decision> queue(long branchId) {
        final long started = MethodTiming.start(OrderAcceptance.class, "queue(long)");
        try {
            authorization.requireBranchAccess(branchId);
            authorization.requirePermission(PermissionName.ORDER_VIEW);
            return readBranchQueue(branchId);
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "queue(long)");
        }
    }

    /**
     * Reads the queue for the branch bound to a live native staff credential. Verification checks
     * the parent session, staff role, branch membership and ORDER_VIEW permission. The request
     * cannot supply or override the branch.
     *
     * @param bearer staff device Authorization header
     * @param page zero-based page of matching orders, or null for the older queue format
     * @param query optional order-number search
     * @param revision cursor returned for the requested page
     * @param scope orders awaiting a reply, handled orders, or the full search
     * @return assigned branch and its current queue
     */
    @Transactional(
            readOnly = true,
            isolation = org.springframework.transaction.annotation.Isolation.REPEATABLE_READ)
    public DeviceQueue deviceQueue(
            String bearer, Integer page, String query, String revision, String scope) {
        final long started =
                MethodTiming.start(
                        OrderAcceptance.class, "deviceQueue(String,Integer,String,String,String)");
        try {
            var device = devices.verify(bearer);
            var resolvedIds = resolvedQueueNotifications(device);
            if (page == null) {
                var orders = readBranchQueue(device.branchId());
                return new DeviceQueue(
                        device.branchId(),
                        orders,
                        0,
                        orders.size(),
                        null,
                        false,
                        java.util.Map.of(),
                        resolvedIds);
            }
            String search = query == null ? "" : query.trim().toLowerCase(java.util.Locale.ROOT);
            if (page < 0 || search.length() > 40)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Check the order search or page.");
            String stateFilter =
                    switch (scope) {
                        case "pending" -> " AND a.state='PENDING' AND o.order_status='CONFIRMED'";
                        case "handled" -> " AND a.state<>'PENDING' AND o.order_status='CONFIRMED'";
                        case "preparing" -> " AND o.order_status='PREPARING'";
                        case "ready" ->
                                " AND o.order_status IN ('READY_FOR_DELIVERY','READY_FOR_PICKUP')";
                        case "all" ->
                                " AND o.order_status IN"
                                    + " ('CONFIRMED','PREPARING','READY_FOR_DELIVERY','READY_FOR_PICKUP')";
                        default ->
                                throw new ResponseStatusException(
                                        HttpStatus.BAD_REQUEST, "Choose a queue view.");
                    };
            String filter =
                    """
FROM orders o
LEFT JOIN paid_order_acceptance a ON a.order_id=o.id AND a.branch_id=o.branch_id
LEFT JOIN staff_users u ON u.id=a.handler_id
WHERE o.branch_id=? AND strpos(lower(o.order_number),?)>0
  AND (a.order_id IS NOT NULL OR EXISTS (
      SELECT 1 FROM payments p WHERE p.order_id=o.id AND p.payment_status='PAID'))
"""
                            + stateFilter;
            String queueDeadline = "coalesce(a.deadline,o.created_at AT TIME ZONE 'Asia/Kolkata')";
            long total =
                    jdbc.queryForObject(
                            "SELECT count(*) " + filter, Long.class, device.branchId(), search);
            OffsetDateTime deadline = null;
            long anchorId = 0;
            if (page > 0 && revision != null && revision.length() <= 65) {
                String[] cursor = revision.split(",", -1);
                if (cursor.length == 2) {
                    try {
                        var parsedDeadline = OffsetDateTime.parse(cursor[0]);
                        long parsedId = Long.parseLong(cursor[1]);
                        if (parsedId > 0) {
                            deadline = parsedDeadline;
                            anchorId = parsedId;
                        }
                    } catch (java.time.DateTimeException | NumberFormatException invalid) {
                        // Restart for outdated clients or an invalid boundary.
                    }
                }
            }
            boolean restarted = page > 0 && deadline == null;
            // A decision can change state or leave the queue. The immutable deadline and
            // order ID keep later pages reachable without shifting rows across the cursor.
            var rows =
                    jdbc.query(
                            "SELECT o.order_number,CASE WHEN o.order_status IN"
                                    + " ('PREPARING','READY_FOR_DELIVERY','READY_FOR_PICKUP') THEN"
                                    + " o.order_status ELSE coalesce(a.state,o.order_status) END AS"
                                    + " state,"
                                    + queueDeadline
                                    + " AS deadline,coalesce(a.stage,0) AS stage,u.full_name,o.id"
                                    + " AS order_id, o.fulfillment_type,o.total_amount,(SELECT"
                                    + " coalesce(sum(i.quantity),0) FROM order_items i WHERE"
                                    + " i.order_id=o.id) AS item_count "
                                    + filter
                                    + " AND (CAST(? AS timestamptz) IS NULL OR"
                                    + " ("
                                    + queueDeadline
                                    + ",o.id)>(?,?)) ORDER BY "
                                    + queueDeadline
                                    + ",o.id LIMIT ?",
                            (rs, row) ->
                                    new QueueRow(
                                            decision(rs),
                                            rs.getLong("order_id"),
                                            new DeviceSummary(
                                                    rs.getString("fulfillment_type"),
                                                    rs.getBigDecimal("total_amount"),
                                                    rs.getLong("item_count"))),
                            device.branchId(),
                            search,
                            deadline,
                            deadline,
                            anchorId,
                            DEVICE_QUEUE_PAGE_SIZE + 1);
            var visible = rows.subList(0, Math.min(rows.size(), DEVICE_QUEUE_PAGE_SIZE));
            String next = null;
            if (rows.size() > visible.size()) {
                var last = visible.getLast();
                next = last.decision().deadline() + "," + last.orderId();
            }
            return new DeviceQueue(
                    device.branchId(),
                    visible.stream().map(QueueRow::decision).toList(),
                    restarted ? 0 : page,
                    total,
                    next,
                    restarted,
                    visible.stream()
                            .collect(
                                    java.util.stream.Collectors.toMap(
                                            row -> row.decision().orderNumber(),
                                            QueueRow::summary)),
                    resolvedIds);
        } finally {
            MethodTiming.finish(
                    started,
                    OrderAcceptance.class,
                    "deviceQueue(String,Integer,String,String,String)");
        }
    }

    /**
     * Reads acceptance rows for an already authorized branch, with pending items first.
     *
     * @param branchId authorized branch
     * @return current branch queue in desk order
     */
    private List<Decision> readBranchQueue(long branchId) {
        final long started = MethodTiming.start(OrderAcceptance.class, "readBranchQueue(long)");
        try {
            return jdbc.query(
                    """
                    SELECT o.order_number,a.state,a.deadline,a.stage,u.full_name
                    FROM paid_order_acceptance a JOIN orders o ON o.id=a.order_id
                    LEFT JOIN staff_users u ON u.id=a.handler_id
                    WHERE a.branch_id=? AND o.branch_id=a.branch_id AND o.order_status='CONFIRMED'
                    ORDER BY (a.state='PENDING') DESC,a.deadline,a.order_id LIMIT 50
                    """,
                    (rs, row) -> decision(rs),
                    branchId);
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "readBranchQueue(long)");
        }
    }

    /**
     * Applies at most one branch decision under the same order lock used by cancellation.
     *
     * @param number order reference
     * @param requestKey idempotency key
     * @param command action and optional reason
     * @return authoritative decision after this attempt
     */
    @Transactional
    public Decision decide(String number, UUID requestKey, Command command) {
        final long started =
                MethodTiming.start(OrderAcceptance.class, "decide(String,UUID,Command)");
        try {
            return decide(number, requestKey, command, null, null);
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "decide(String,UUID,Command)");
        }
    }

    /** Applies a device decision using the same locking, auditing and idempotency as the desk. */
    @Transactional
    public Decision deviceDecide(String bearer, String number, UUID requestKey, Command command) {
        final long started =
                MethodTiming.start(
                        OrderAcceptance.class, "deviceDecide(String,String,UUID,Command)");
        try {
            var device = devices.verify(bearer);
            return withResolvedNotifications(
                    device, decide(number, requestKey, command, device, bearer));
        } finally {
            MethodTiming.finish(
                    started, OrderAcceptance.class, "deviceDecide(String,String,UUID,Command)");
        }
    }

    /** Loads an authoritative branch-scoped decision after an interrupted submission. */
    @Transactional(readOnly = true)
    public Decision deviceDecision(String bearer, String number) {
        final long started =
                MethodTiming.start(OrderAcceptance.class, "deviceDecision(String,String)");
        try {
            var device = devices.verify(bearer);
            var result =
                    jdbc
                            .query(
                                    """
SELECT o.order_number,a.state,a.deadline,a.stage,u.full_name
FROM paid_order_acceptance a JOIN orders o ON o.id=a.order_id
LEFT JOIN staff_users u ON u.id=a.handler_id
WHERE o.branch_id=? AND a.branch_id=o.branch_id AND o.order_number=?
""",
                                    (rs, row) -> decision(rs),
                                    device.branchId(),
                                    number)
                            .stream()
                            .findFirst()
                            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            return withResolvedNotifications(device, result);
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "deviceDecision(String,String)");
        }
    }

    /** Reconciles acceptance alerts from all queue views, including orders handled elsewhere. */
    private List<UUID> resolvedQueueNotifications(StaffDeviceSessions.Device device) {
        final long started =
                MethodTiming.start(
                        OrderAcceptance.class,
                        "resolvedQueueNotifications(StaffDeviceSessions.Device)");
        try {
            return jdbc.queryForList(
                    """
SELECT n.id FROM staff_native_push_outbox n
JOIN staff_order_alerts e ON e.id=n.event_id
JOIN orders o ON o.id=e.order_id
LEFT JOIN paid_order_acceptance a ON a.order_id=o.id
WHERE n.session_id=? AND o.branch_id=? AND e.branch_id=o.branch_id
  AND n.kind IN ('NEW_ORDER','ACCEPTANCE_DUE','ACCEPTANCE_BACKUP','ACCEPTANCE_MANAGER')
  AND (o.order_status<>'CONFIRMED' OR (a.order_id IS NOT NULL AND a.state<>'PENDING')
       OR (n.kind<>'NEW_ORDER' AND (LEAST(a.deadline,a.next_action_at)<=clock_timestamp()
           OR (n.kind='ACCEPTANCE_DUE' AND a.stage<>0)
           OR (n.kind='ACCEPTANCE_BACKUP' AND a.stage<>1)
           OR (n.kind='ACCEPTANCE_MANAGER' AND a.stage<>2))))
ORDER BY n.next_at DESC,n.id LIMIT 1000
""",
                    UUID.class,
                    device.id(),
                    device.branchId());
        } finally {
            MethodTiming.finish(
                    started,
                    OrderAcceptance.class,
                    "resolvedQueueNotifications(StaffDeviceSessions.Device)");
        }
    }

    /** Only the authenticated device's opaque alert IDs, never another device or order. */
    private Decision withResolvedNotifications(StaffDeviceSessions.Device device, Decision result) {
        final long started =
                MethodTiming.start(
                        OrderAcceptance.class,
                        "withResolvedNotifications(StaffDeviceSessions.Device,Decision)");
        try {
            if ("PENDING".equals(result.state())) return result;
            var ids =
                    jdbc.queryForList(
                            """
SELECT n.id FROM staff_native_push_outbox n
JOIN staff_order_alerts e ON e.id=n.event_id
JOIN orders o ON o.id=e.order_id
WHERE n.session_id=? AND o.branch_id=? AND e.branch_id=o.branch_id AND o.order_number=?
""",
                            UUID.class,
                            device.id(),
                            device.branchId(),
                            result.orderNumber());
            return new Decision(
                    result.orderNumber(),
                    result.state(),
                    result.deadline(),
                    result.stage(),
                    result.handler(),
                    ids);
        } finally {
            MethodTiming.finish(
                    started,
                    OrderAcceptance.class,
                    "withResolvedNotifications(StaffDeviceSessions.Device,Decision)");
        }
    }

    /** Applies one validated command in an existing transaction to the locked order. */
    private Decision decide(
            String number,
            UUID requestKey,
            Command command,
            StaffDeviceSessions.Device device,
            String bearer) {
        final long started =
                MethodTiming.start(
                        OrderAcceptance.class,
                        "decide(String,UUID,Command,StaffDeviceSessions.Device,String)");
        try {
            if (requestKey == null
                    || command == null
                    || !("ACCEPT".equals(command.action()) || "DECLINE".equals(command.action()))) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Choose accept or decline.");
            }
            String reason = command.reason() == null ? "" : command.reason().trim();
            if (reason.length() > 240 || ("DECLINE".equals(command.action()) && reason.isBlank())) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Provide a decline reason of up to 240 characters.");
            }
            var order =
                    orders.findForUpdate(number)
                            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            var permission =
                    "ACCEPT".equals(command.action())
                            ? PermissionName.ORDER_START_PREPARATION
                            : PermissionName.ORDER_CANCEL;
            long actor;
            if (device == null) {
                authorization.requireBranchAccess(order.getBranch().getId());
                authorization.requirePermission(permission);
                actor = authorization.getCurrentStaff().getId();
            } else {
                if (device.branchId() != order.getBranch().getId()) {
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND);
                }
                actor = devices.verify(bearer, permission).staffId();
            }
            long id = order.getId();
            var keys =
                    jdbc.queryForList(
                            "SELECT actor_id,action,reason FROM paid_order_acceptance_decisions"
                                    + " WHERE order_id=? AND request_key=?",
                            id,
                            requestKey);
            if (!keys.isEmpty()) {
                var key = keys.getFirst();
                if (!Long.valueOf(actor).equals(key.get("actor_id"))
                        || !command.action().equals(key.get("action"))
                        || !reason.equals(key.get("reason"))) {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT, "Request key was already used.");
                }
                return load(id);
            }
            if (jdbc.update(
                            """
UPDATE paid_order_acceptance a SET state=?,handler_id=?,decided_at=clock_timestamp()
WHERE a.order_id=? AND a.state='PENDING' AND a.deadline>clock_timestamp()
  AND EXISTS (SELECT 1 FROM orders o WHERE o.id=a.order_id
    AND o.branch_id=a.branch_id AND o.order_status='CONFIRMED')
""",
                            "ACCEPT".equals(command.action()) ? "ACCEPTED" : "DECLINED",
                            actor,
                            id)
                    != 1) return load(id);
            jdbc.update(
                    "INSERT INTO"
                        + " paid_order_acceptance_decisions(order_id,request_key,actor_id,action,reason)"
                        + " VALUES (?,?,?,?,?)",
                    id,
                    requestKey,
                    actor,
                    command.action(),
                    reason);
            if ("DECLINE".equals(command.action())) {
                corrections.cancelUnaccepted(order, requestKey, reason);
            } else {
                customerNotifications.correction(
                        id,
                        requestKey,
                        "Branch accepted your order",
                        "The branch has acknowledged your paid order. Check your order for the"
                                + " latest status.");
            }
            return load(id);
        } finally {
            MethodTiming.finish(
                    started,
                    OrderAcceptance.class,
                    "decide(String,UUID,Command,StaffDeviceSessions.Device,String)");
        }
    }

    /**
     * Loads a single persisted decision.
     *
     * @param id order ID
     * @return the acceptance record
     */
    private Decision load(long id) {
        final long started = MethodTiming.start(OrderAcceptance.class, "load(long)");
        try {
            return jdbc
                    .query(
                            """
                            SELECT o.order_number,a.state,a.deadline,a.stage,u.full_name
                            FROM paid_order_acceptance a JOIN orders o ON o.id=a.order_id
                            LEFT JOIN staff_users u ON u.id=a.handler_id WHERE a.order_id=?
                            """,
                            (rs, row) -> decision(rs),
                            id)
                    .stream()
                    .findFirst()
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "load(long)");
        }
    }

    /**
     * Maps one acceptance record without exposing contact information.
     *
     * @param rs the selected row
     * @return mapped decision
     * @throws SQLException if the row cannot be read
     */
    private static Decision decision(ResultSet rs) throws SQLException {
        final long started = MethodTiming.start(OrderAcceptance.class, "decision(ResultSet)");
        try {
            return new Decision(
                    rs.getString("order_number"),
                    rs.getString("state"),
                    rs.getObject("deadline", OffsetDateTime.class),
                    rs.getInt("stage"),
                    rs.getString("full_name"));
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "decision(ResultSet)");
        }
    }

    /**
     * Lists due pending decisions in bounded order for the background job.
     *
     * @return order references eligible for escalation
     */
    public List<String> due() {
        final long started = MethodTiming.start(OrderAcceptance.class, "due()");
        try {
            return jdbc.queryForList(
                    """
SELECT o.order_number FROM paid_order_acceptance a JOIN orders o ON o.id=a.order_id
WHERE (a.state='PENDING' OR (a.state='TIMED_OUT' AND a.reconciled_at IS NULL))
    AND a.next_action_at<=clock_timestamp()
ORDER BY a.next_action_at,a.order_id LIMIT 50
""",
                    String.class);
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "due()");
        }
    }

    /**
     * Advances a due order under the order lock. A timeout pauses checkout before reconciliation.
     *
     * @param number order reference from the due queue
     */
    @Transactional
    public void advance(String number) {
        final long started = MethodTiming.start(OrderAcceptance.class, "advance(String)");
        try {
            var order = orders.findForUpdate(number).orElse(null);
            if (order == null) return;
            long id = order.getId();
            long branchId = order.getBranch().getId();
            boolean timedOut =
                    Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS(SELECT 1 FROM paid_order_acceptance WHERE"
                                        + " order_id=? AND state='TIMED_OUT' AND reconciled_at IS"
                                        + " NULL AND next_action_at<=clock_timestamp())",
                                    Boolean.class,
                                    id));
            if (timedOut) {
                if ("CONFIRMED".equals(order.getOrderStatus().name())) {
                    corrections.cancelUnaccepted(
                            order, UUID.randomUUID(), "Branch did not accept the order in time.");
                }
                jdbc.update(
                        "UPDATE paid_order_acceptance SET reconciled_at=clock_timestamp() WHERE"
                                + " order_id=?",
                        id);
                return;
            }
            if (!"CONFIRMED".equals(order.getOrderStatus().name())) {
                jdbc.update(
                        "UPDATE paid_order_acceptance SET"
                            + " state='CANCELLED',decided_at=clock_timestamp() WHERE order_id=? AND"
                            + " state='PENDING'",
                        id);
                return;
            }
            if (jdbc.update(
                            """
UPDATE paid_order_acceptance SET state='TIMED_OUT',decided_at=clock_timestamp(),
    next_action_at=clock_timestamp()
WHERE order_id=? AND state='PENDING' AND deadline<=clock_timestamp()
""",
                            id)
                    == 1) {
                jdbc.update(
                        "UPDATE branch_order_acceptance_settings SET"
                                + " paused_at=clock_timestamp(),"
                                + " pause_token=gen_random_uuid() WHERE branch_id=?",
                        branchId);
                jdbc.update(
                        """
INSERT INTO paid_order_acceptance_escalations(order_id,stage,target_staff_id)
SELECT order_id,3,manager_id FROM paid_order_acceptance WHERE order_id=?
ON CONFLICT(order_id,stage) DO NOTHING
""",
                        id);
                publishAlerts(id);
                return;
            }
            jdbc.update(
                    """
WITH advanced AS (
   UPDATE paid_order_acceptance SET stage=stage+1,
     next_action_at=CASE WHEN stage=0 THEN
       opened_at + (deadline-opened_at)*2/3 ELSE deadline END
   WHERE order_id=? AND state='PENDING' AND stage<2 AND next_action_at<=clock_timestamp()
   RETURNING order_id,stage,backup_id,manager_id)
INSERT INTO paid_order_acceptance_escalations(order_id,stage,target_staff_id)
SELECT order_id,stage,CASE WHEN stage=1 THEN backup_id ELSE manager_id END FROM advanced
ON CONFLICT(order_id,stage) DO NOTHING
""",
                    id);
            publishAlerts(id);
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "advance(String)");
        }
    }

    /**
     * Postpones a failed reconciliation so later deadlines can still be processed.
     *
     * @param number order that failed reconciliation
     */
    public void defer(String number) {
        final long started = MethodTiming.start(OrderAcceptance.class, "defer(String)");
        try {
            jdbc.update(
                    """
UPDATE paid_order_acceptance a SET next_action_at=clock_timestamp()+interval '1 minute'
FROM orders o WHERE o.id=a.order_id AND o.order_number=?
    AND a.state='TIMED_OUT' AND a.reconciled_at IS NULL
""",
                    number);
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "defer(String)");
        }
    }

    /**
     * Resumes checkout after a branch manager reviews the timeout and staffing.
     *
     * @param branchId branch with a pending pause
     * @param pauseToken identifies the timeout state reviewed by the manager
     */
    @Transactional
    public void resume(long branchId, UUID pauseToken) {
        final long started = MethodTiming.start(OrderAcceptance.class, "resume(long,UUID)");
        try {
            authorization.requireBranchAccess(branchId);
            if (!"MANAGER".equals(authorization.getCurrentStaff().getRole().getName())) {
                authorization.requirePermission(PermissionName.BRANCH_MANAGE);
            }
            if (pauseToken == null) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Choose the current checkout pause.");
            }
            if (jdbc.update(
                            """
UPDATE branch_order_acceptance_settings SET paused_at=NULL,pause_token=NULL
WHERE branch_id=? AND paused_at IS NOT NULL AND pause_token=?
""",
                            branchId,
                            pauseToken)
                    != 1) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Checkout pause changed. Review the branch status again.");
            }
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "resume(long,UUID)");
        }
    }

    /**
     * Publishes the first alert for the enrolled order tied to a provider payment.
     *
     * @param paymentId captured payment identifier
     */
    private void publishAlertsForPayment(long paymentId) {
        final long started =
                MethodTiming.start(OrderAcceptance.class, "publishAlertsForPayment(long)");
        try {
            var ids =
                    jdbc.queryForList(
                            "SELECT order_id FROM payments WHERE id=? AND order_id IS NOT NULL",
                            Long.class,
                            paymentId);
            ids.forEach(this::publishAlerts);
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "publishAlertsForPayment(long)");
        }
    }

    /**
     * Writes escalation alerts to the existing inbox and dispatch outbox in the order transaction.
     *
     * @param orderId order undergoing acceptance
     */
    private void publishAlerts(long orderId) {
        final long started = MethodTiming.start(OrderAcceptance.class, "publishAlerts(long)");
        try {
            if (!alerts.enabled()) return;
            jdbc.update(
                    """
INSERT INTO staff_order_alerts
    (environment,event_key,order_id,branch_id,kind,required_permission,title,message,target_staff_id)
SELECT ?, 'acceptance:' || a.order_id || ':' || x.stage,a.order_id,a.branch_id,
    CASE x.stage WHEN 0 THEN 'ACCEPTANCE_DUE' WHEN 1 THEN 'ACCEPTANCE_BACKUP'
      WHEN 2 THEN 'ACCEPTANCE_MANAGER' ELSE 'ACCEPTANCE_TIMEOUT' END,
    'ORDER_VIEW',
    CASE WHEN x.stage=3 THEN 'Branch acceptance timed out' ELSE 'Paid order needs acceptance' END,
    CASE WHEN x.stage=3 THEN 'Checkout paused. Review this order and resume when staffed.'
      ELSE 'Open the order desk to respond before the deadline.' END,
    x.target_staff_id
FROM paid_order_acceptance a JOIN paid_order_acceptance_escalations x ON x.order_id=a.order_id
WHERE a.order_id=? AND
    ((a.state='PENDING' AND x.stage=a.stage) OR (a.state='TIMED_OUT' AND x.stage=3))
ON CONFLICT(environment,event_key) DO NOTHING
""",
                    alerts.scope(),
                    orderId);
        } finally {
            MethodTiming.finish(started, OrderAcceptance.class, "publishAlerts(long)");
        }
    }
}
