package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

/**
 * Pilot dispatch: single order per rider/window, with database enforced capacity and branch
 * isolation.
 */
@Service
@RequiredArgsConstructor
public class DeliveryDispatchPilotService {

    private final EnhancementProperties flags;

    private final StaffAuthorizationService staff;

    private final JdbcTemplate jdbc;

    private final Clock inventoryClock;
    private final DeliveryTrips trips;

    @org.springframework.beans.factory.annotation.Value(
            "${gokul.delivery.trips.max-ready-hold-minutes:10}")
    private int maxReadyHoldMinutes = 10;

    /**
     * Immutable board row data contract.
     *
     * @param orderId the order id
     * @param orderNumber the order number
     * @param windowId the window id
     * @param date the date
     * @param start the start
     * @param end the end
     * @param orderStatus the order status
     * @param riderId the rider id
     * @param state the state
     * @param customerPhone the customer phone
     * @param address the address
     * @param tripId grouped trip currently holding the assignment
     * @param returnedNeedsPreparation whether the returned parcel has exceeded its ready hold
     * @param preferredArrival customer requested arrival, not a guaranteed ETA
     */
    public record BoardRow(
            long orderId,
            String orderNumber,
            long windowId,
            LocalDate date,
            LocalTime start,
            LocalTime end,
            String orderStatus,
            Long riderId,
            String state,
            String customerPhone,
            String address,
            UUID tripId,
            boolean returnedNeedsPreparation,
            LocalTime preferredArrival) {}

    /**
     * Immutable rider data contract.
     *
     * @param id the id
     * @param displayName the display name
     * @param active the active
     */
    public record Rider(long id, String displayName, boolean active) {}

    /**
     * Immutable assignment data contract.
     *
     * @param orderId the order id
     * @param riderId the rider id
     * @param windowId the window id
     * @param state the state
     */
    public record Assignment(long orderId, long riderId, long windowId, String state) {}

    /**
     * Returns the current dispatch horizon plus orders from earlier windows whose partner bookings
     * still need reconciliation or delivery confirmation.
     *
     * <p>Reads {@code delivery_capacity_windows}, {@code delivery_pilot_assignments}, {@code
     * orders}.
     *
     * @param branchId the branch id supplied to this method
     * @return the {@code List<BoardRow>} result
     */
    @Transactional(readOnly = true)
    public List<BoardRow> board(long branchId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryDispatchPilotService.class, "board(long)");
        try {
            requireBranch(branchId);
            return jdbc.query(
                    """
SELECT o.id, o.order_number, w.id, w.service_date, COALESCE(o.delivery_promise_start,w.starts_at), COALESCE(o.delivery_promise_end,w.ends_at),
       o.order_status, a.rider_id, a.state, o.customer_phone, o.delivery_address_line, a.trip_id,
       ("""
                            + DeliveryOperations.EXPIRED_RETURN
                            + """
       ) AS returned_needs_preparation, o.delivery_preferred_arrival
FROM orders o JOIN delivery_capacity_windows w ON w.id = o.delivery_window_id
LEFT JOIN delivery_pilot_assignments a ON a.order_id = o.id
WHERE o.branch_id = ? AND o.fulfillment_type = 'DELIVERY'
  AND (w.service_date BETWEEN ? AND ?
      OR (o.order_status IN ('READY_FOR_DELIVERY','OUT_FOR_DELIVERY') AND EXISTS (
          SELECT 1 FROM delivery_partner_fallback f WHERE f.order_id=o.id
            AND f.state IN ('UNCERTAIN','CONFIRMED','COLLECTED','RETURNED'))))
  AND (o.order_status IN ('CONFIRMED', 'PREPARING', 'READY_FOR_DELIVERY', 'OUT_FOR_DELIVERY')
      OR (o.order_status = 'DELIVERED' AND a.actual_journey_cost IS NULL))
ORDER BY w.service_date, w.starts_at, o.id
""",
                    (rs, row) ->
                            new BoardRow(
                                    rs.getLong(1),
                                    rs.getString(2),
                                    rs.getLong(3),
                                    rs.getDate(4).toLocalDate(),
                                    rs.getTime(5).toLocalTime(),
                                    rs.getTime(6).toLocalTime(),
                                    rs.getString(7),
                                    (Long) rs.getObject(8),
                                    rs.getString(9),
                                    rs.getString(10),
                                    rs.getString(11),
                                    rs.getObject(12, UUID.class),
                                    rs.getBoolean(13),
                                    rs.getObject(14, LocalTime.class)),
                    Math.max(2, Math.min(60, maxReadyHoldMinutes)),
                    branchId,
                    Date.valueOf(LocalDate.now(inventoryClock)),
                    Date.valueOf(LocalDate.now(inventoryClock).plusDays(2)));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, DeliveryDispatchPilotService.class, "board(long)");
        }
    }

    /**
     * Returns riders information for delivery dispatch pilot.
     *
     * <p>Reads {@code delivery_pilot_riders}.
     *
     * @param branchId the branch id supplied to this method
     * @return the {@code List<Rider>} result
     */
    @Transactional(readOnly = true)
    public List<Rider> riders(long branchId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryDispatchPilotService.class, "riders(long)");
        try {
            requireBranch(branchId);
            return jdbc.query(
                    "SELECT id, display_name, active FROM delivery_pilot_riders WHERE branch_id = ?"
                            + " ORDER BY id",
                    (rs, index) -> new Rider(rs.getLong(1), rs.getString(2), rs.getBoolean(3)),
                    branchId);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, DeliveryDispatchPilotService.class, "riders(long)");
        }
    }

    /**
     * Adds rider.
     *
     * @param branchId the branch id
     * @param name the name
     * @return the add rider result
     */
    @Transactional
    public Rider addRider(long branchId, String name) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryDispatchPilotService.class, "addRider(long,String)");
        try {
            requireBranch(branchId);
            if (name == null || name.isBlank() || name.length() > 100)
                throw new IllegalArgumentException("Rider name is required.");
            Long id =
                    jdbc.queryForObject(
                            "INSERT INTO delivery_pilot_riders(branch_id, display_name) VALUES (?,"
                                    + " ?) RETURNING id",
                            Long.class,
                            branchId,
                            name.trim());
            return new Rider(id, name.trim(), true);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryDispatchPilotService.class,
                    "addRider(long,String)");
        }
    }

    /**
     * Returns availability information for delivery dispatch pilot.
     *
     * <p>Reads {@code delivery_capacity_windows}, {@code delivery_pilot_assignments}, {@code
     * delivery_pilot_riders}, {@code delivery_zones}.
     *
     * <p>Writes {@code delivery_rider_availability}.
     *
     * @param branchId the branch id supplied to this method
     * @param riderId the rider id supplied to this method
     * @param windowId the window id supplied to this method
     * @param available the available supplied to this method
     * @throws IllegalArgumentException when the method rejects the request with {@code Rider or
     *     branch window is unavailable.}
     * @throws IllegalStateException when the method rejects the request with {@code Resolve this
     *     rider's active delivery before removing availability.}
     */
    @Transactional
    public void availability(long branchId, long riderId, long windowId, boolean available) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryDispatchPilotService.class, "availability(long,long,long,boolean)");
        try {
            requireBranch(branchId);
            // Serialize change of availability with offer reservation and acceptance.
            jdbc.queryForList(
                    "SELECT id FROM delivery_pilot_riders WHERE id=? AND branch_id=? FOR UPDATE",
                    Long.class,
                    riderId,
                    branchId);
            if (jdbc.queryForObject(
                                    "SELECT count(*) FROM delivery_pilot_riders WHERE id = ? AND"
                                            + " branch_id = ? AND active",
                                    Integer.class,
                                    riderId,
                                    branchId)
                            != 1
                    || jdbc.queryForObject(
                                    """
SELECT count(*) FROM delivery_capacity_windows w JOIN delivery_zones z ON z.id = w.zone_id
WHERE w.id = ? AND z.branch_id = ? AND (NOT ? OR (
    z.active AND NOT z.rider_paused AND NOT w.paused
    AND (w.service_date + w.ends_at) AT TIME ZONE 'Asia/Kolkata' > ?))
""",
                                    Integer.class,
                                    windowId,
                                    branchId,
                                    available,
                                    java.time.OffsetDateTime.now(inventoryClock))
                            != 1)
                throw new IllegalArgumentException("Rider or branch window is unavailable.");
            // The recurring generator takes the same rider lock and rejects overlapping
            // availability. Manual changes must not create the capacity it deliberately skips.
            if (available
                    && Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    """
                                    SELECT EXISTS(
                                        SELECT 1 FROM delivery_rider_availability a
                                        JOIN delivery_capacity_windows w ON w.id=a.window_id
                                        JOIN delivery_zones existing ON existing.id=w.zone_id AND existing.archived_at IS NULL
                                        JOIN delivery_capacity_windows target ON target.id=?
                                        WHERE a.rider_id=? AND a.available AND w.id<>target.id
                                        AND w.service_date=target.service_date
                                        AND w.starts_at<target.ends_at
                                        AND w.ends_at>target.starts_at)
                                    """,
                                    Boolean.class,
                                    windowId,
                                    riderId)))
                throw new IllegalArgumentException(
                        "Rider is already available in an overlapping delivery window.");
            if (!available
                    && jdbc.queryForObject(
                                    """
SELECT count(*) FROM delivery_pilot_assignments
WHERE rider_id = ? AND window_id = ? AND state IN ('ASSIGNED', 'DISPATCHED')
""",
                                    Integer.class,
                                    riderId,
                                    windowId)
                            > 0)
                throw new IllegalStateException(
                        "Resolve this rider's active delivery before removing availability.");
            jdbc.update(
                    """
INSERT INTO delivery_rider_availability(rider_id, window_id, available) VALUES (?, ?, ?)
ON CONFLICT (rider_id, window_id) DO UPDATE SET available = EXCLUDED.available
""",
                    riderId,
                    windowId,
                    available);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryDispatchPilotService.class,
                    "availability(long,long,long,boolean)");
        }
    }

    /**
     * Assigns delivery dispatch pilot data and returns the {@code Assignment} result.
     *
     * <p>Reads {@code delivery_capacity_windows}, {@code delivery_pilot_assignments}, {@code
     * delivery_pilot_riders}, {@code delivery_rider_availability}, {@code orders}.
     *
     * <p>Locks the selected order, capacity window and rider rows before assigning the delivery.
     *
     * <p>Writes {@code delivery_pilot_assignments}.
     *
     * @param branchId the branch id supplied to this method
     * @param orderId the order id supplied to this method
     * @param riderId the rider id supplied to this method
     * @return the {@code Assignment} result
     * @throws IllegalStateException when the method rejects the request with {@code Branch rider
     *     capacity is full.}; {@code Order already has a rider; resolve the assignment first.};
     *     {@code Order is not ready for rider assignment.}; {@code Rider is unavailable for this
     *     window.}
     */
    @Transactional
    public Assignment assign(long branchId, long orderId, long riderId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryDispatchPilotService.class, "assign(long,long,long)");
        try {
            requireBranch(branchId);
            var orders =
                    jdbc.query(
                            """
SELECT o.delivery_window_id FROM orders o WHERE o.id = ? AND o.branch_id = ?
    AND o.fulfillment_type = 'DELIVERY' AND o.order_status = 'READY_FOR_DELIVERY'
FOR UPDATE
""",
                            (rs, row) -> rs.getLong(1),
                            orderId,
                            branchId);
            if (orders.isEmpty())
                throw new IllegalStateException("Order is not ready for rider assignment.");
            long windowId = orders.getFirst();
            if (hasActivePartnerBooking(orderId))
                throw new IllegalStateException(
                        "Release the partner booking before assigning a rider.");
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            "SELECT EXISTS(SELECT 1 FROM delivery_pilot_assignments WHERE"
                                    + " order_id=? AND rider_id=? AND trip_id IS NULL AND"
                                    + " state='ASSIGNED')",
                            Boolean.class,
                            orderId,
                            riderId))) {
                return new Assignment(orderId, riderId, windowId, "ASSIGNED");
            }
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            "SELECT EXISTS(SELECT 1 FROM delivery_trip_stops WHERE order_id=? AND"
                                    + " active)",
                            Boolean.class,
                            orderId)))
                throw new IllegalStateException("Resolve the existing grouped trip first.");
            var riders =
                    jdbc.query(
                            """
SELECT r.id FROM delivery_pilot_riders r JOIN delivery_rider_availability a ON a.rider_id = r.id
JOIN delivery_capacity_windows w ON w.id = a.window_id JOIN delivery_zones z ON z.id=w.zone_id
WHERE z.branch_id=r.branch_id AND z.active AND NOT z.rider_paused AND r.id = ? AND r.branch_id = ? AND r.active AND a.window_id = ? AND a.available
  AND NOT w.paused AND w.service_date >= ? FOR UPDATE OF r
""",
                            (rs, row) -> rs.getLong(1),
                            riderId,
                            branchId,
                            windowId,
                            Date.valueOf(LocalDate.now(inventoryClock)));
            if (riders.isEmpty())
                throw new IllegalStateException("Rider is unavailable for this window.");
            jdbc.queryForObject(
                    "SELECT id FROM delivery_capacity_windows WHERE id=? FOR NO KEY UPDATE",
                    Long.class,
                    windowId);
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            "SELECT EXISTS(SELECT 1 FROM delivery_trips WHERE rider_id=? AND state"
                                    + " IN ('OFFERED','ACCEPTED','IN_PROGRESS'))",
                            Boolean.class,
                            riderId)))
                throw new IllegalStateException("The rider already has a grouped trip.");
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
                            SELECT EXISTS (SELECT 1 FROM rider_devices WHERE rider_id=? AND
                                (revoked OR expires_at<=clock_timestamp() OR shift<>'ACTIVE'
                                    OR last_seen<=clock_timestamp()-interval '2 minutes'))
                            """,
                            Boolean.class,
                            riderId))) {
                throw new IllegalStateException(
                        "The approved rider device must be on an active shift.");
            }
            if (jdbc.queryForObject(
                            """
SELECT count(*) FROM delivery_pilot_assignments a JOIN orders o ON o.id = a.order_id
WHERE o.branch_id = ? AND a.window_id = ? AND a.state IN ('ASSIGNED', 'DISPATCHED')
""",
                            Integer.class,
                            branchId,
                            windowId)
                    >= jdbc.queryForObject(
                            "SELECT rider_capacity FROM delivery_capacity_windows WHERE id = ?",
                            Integer.class,
                            windowId))
                throw new IllegalStateException("Branch rider capacity is full.");
            int inserted =
                    jdbc.update(
                            """
INSERT INTO delivery_pilot_assignments(order_id, rider_id, window_id, state)
VALUES (?, ?, ?, 'ASSIGNED') ON CONFLICT (order_id) DO UPDATE SET
    rider_id = EXCLUDED.rider_id, window_id=EXCLUDED.window_id, trip_id=NULL, state = 'ASSIGNED', outcome = NULL,
    updated_at = CURRENT_TIMESTAMP
WHERE delivery_pilot_assignments.state = 'EXCEPTION'
""",
                            orderId,
                            riderId,
                            windowId);
            if (inserted != 1)
                throw new IllegalStateException(
                        "Order already has a rider; resolve the assignment first.");
            return new Assignment(orderId, riderId, windowId, "ASSIGNED");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryDispatchPilotService.class,
                    "assign(long,long,long)");
        }
    }

    /**
     * Requires assignment.
     *
     * @param orderId the order id
     */
    public void requireAssignment(long orderId) {
        final long started =
                MethodTiming.start(DeliveryDispatchPilotService.class, "requireAssignment(long)");
        try {
            requireAssignment(orderId, null);
        } finally {
            MethodTiming.finish(
                    started, DeliveryDispatchPilotService.class, "requireAssignment(long)");
        }
    }

    /**
     * Checks the current assignment and requires the explicit locked grouped pickup route for
     * grouped stops.
     */
    public void requireAssignment(long orderId, UUID expectedTrip) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryDispatchPilotService.class, "requireAssignment(long,UUID)");
        try {
            if (hasActivePartnerBooking(orderId)) {
                throw new IllegalStateException(
                        "Use the partner fallback record to verify pickup.");
            }
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            "SELECT EXISTS(SELECT 1 FROM orders o WHERE o.id=? AND "
                                    + DeliveryOperations.EXPIRED_RETURN
                                    + ")",
                            Boolean.class,
                            orderId,
                            Math.max(2, Math.min(60, maxReadyHoldMinutes))))) {
                throw new IllegalStateException(
                        "Send this returned parcel to the kitchen for fresh preparation.");
            }
            if (!flags.isDeliveryDispatchPilot()) return;
            var rider =
                    jdbc.queryForList(
                            """
                            SELECT r.id FROM delivery_pilot_assignments a
                            JOIN delivery_pilot_riders r ON r.id=a.rider_id
                            WHERE a.order_id=? AND a.state='ASSIGNED' AND r.active FOR UPDATE OF r
                            """,
                            Long.class,
                            orderId);
            if (rider.isEmpty()
                    || Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    """
SELECT EXISTS(SELECT 1 FROM rider_devices WHERE rider_id=? AND
    (revoked OR expires_at<=clock_timestamp() OR shift<>'ACTIVE'
    OR last_seen<=clock_timestamp()-interval '2 minutes'))
""",
                                    Boolean.class,
                                    rider.getFirst()))) {
                throw new IllegalStateException("Assign an available rider before dispatch.");
            }
            var tripIds =
                    jdbc.queryForList(
                            "SELECT trip_id FROM delivery_pilot_assignments WHERE order_id=? AND"
                                    + " state='ASSIGNED' AND trip_id IS NOT NULL",
                            UUID.class,
                            orderId);
            if ((!tripIds.isEmpty() && !tripIds.getFirst().equals(expectedTrip))
                    || (tripIds.isEmpty() && expectedTrip != null))
                throw new IllegalStateException(
                        "Use Confirm all pickups for the currently assigned trip.");
            if (expectedTrip != null
                    && !Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    """
SELECT EXISTS(SELECT 1 FROM rider_devices WHERE rider_id=? AND NOT revoked AND shift='ACTIVE'
 AND expires_at>clock_timestamp() AND last_seen>clock_timestamp()-interval '2 minutes'
 AND location_at>clock_timestamp()-interval '2 minutes' AND location_accuracy IS NOT NULL
 AND latitude IS NOT NULL AND longitude IS NOT NULL)
""",
                                    Boolean.class,
                                    rider.getFirst())))
                throw new IllegalStateException(
                        "Refresh the rider's on-duty location before confirming pickups.");
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT EXISTS(SELECT 1 FROM delivery_pilot_assignments a JOIN delivery_trips t ON t.id=a.trip_id
WHERE a.order_id=? AND (t.state NOT IN ('ACCEPTED','IN_PROGRESS') OR
 EXISTS(SELECT 1 FROM delivery_trip_stops s JOIN orders o ON o.id=s.order_id
   LEFT JOIN delivery_pilot_assignments a2 ON a2.order_id=o.id
   JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id JOIN delivery_zones z ON z.id=w.zone_id
   WHERE s.trip_id=t.id AND s.active AND (o.order_status NOT IN ('READY_FOR_DELIVERY','OUT_FOR_DELIVERY','DELIVERED')
    OR a2.trip_id IS DISTINCT FROM t.id OR a2.rider_id IS DISTINCT FROM t.rider_id OR a2.state NOT IN ('ASSIGNED','DISPATCHED')
    OR NOT z.active OR w.paused OR z.rider_paused))
 OR EXISTS(SELECT 1 FROM delivery_trips prev WHERE prev.rider_id=t.rider_id AND prev.id<>t.id AND prev.state='IN_PROGRESS')
                     OR (t.state='ACCEPTED' AND EXISTS(SELECT 1 FROM delivery_trip_stops s JOIN orders o ON o.id=s.order_id
                        JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id WHERE s.trip_id=t.id AND s.active
                        AND (s.eta+GREATEST(interval '0 seconds',clock_timestamp()-t.depart_at)>
                             ((w.service_date+COALESCE(o.delivery_promise_end,w.ends_at)) AT TIME ZONE 'Asia/Kolkata')
                        OR s.eta- GREATEST(interval '0 seconds',t.depart_at-clock_timestamp()) < ((w.service_date+COALESCE(o.delivery_promise_start,w.starts_at)) AT TIME ZONE 'Asia/Kolkata')
                        OR (o.order_status='READY_FOR_DELIVERY' AND (COALESCE(o.delivery_ready_at,o.updated_at) AT TIME ZONE 'Asia/Kolkata')+make_interval(secs=>?)<clock_timestamp()))))))

""",
                            Boolean.class,
                            orderId,
                            (double) (Math.max(2, Math.min(60, maxReadyHoldMinutes)) * 60L))))
                throw new IllegalStateException(
                        "All group orders must be ready and the previous trip completed.");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryDispatchPilotService.class,
                    "requireAssignment(long,UUID)");
        }
    }

    /**
     * Allows only a supervisor to confirm a delivery without the customer code. Records the reason
     * for both single orders and grouped stops under the caller's order lock.
     */
    public void requireSupervisorDeliveryOverride(long orderId, String reason) {
        final long started =
                MethodTiming.start(
                        DeliveryDispatchPilotService.class,
                        "requireSupervisorDeliveryOverride(long,String)");
        try {
            if (hasActivePartnerBooking(orderId))
                throw new IllegalStateException(
                        "Use the partner fallback record to verify delivery.");
            recordSupervisorHandover(orderId, true, reason);
            if (!Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT EXISTS(SELECT 1 FROM orders o JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id WHERE o.id=?
AND (w.service_date+COALESCE(o.delivery_promise_start,w.starts_at)) AT TIME ZONE 'Asia/Kolkata'<=clock_timestamp())
""",
                            Boolean.class,
                            orderId)))
                throw new IllegalStateException("Delivery window has not started.");
            lockTripForCompletion(orderId);
            jdbc.update(
                    """
INSERT INTO delivery_trip_events(trip_id,kind,detail)
SELECT trip_id,'DELIVERY_OVERRIDE',? FROM delivery_pilot_assignments WHERE order_id=? AND trip_id IS NOT NULL
""",
                    "Supervisor "
                            + staff.getCurrentStaff().getId()
                            + " confirmed delivery without customer code",
                    orderId);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryDispatchPilotService.class,
                    "requireSupervisorDeliveryOverride(long,String)");
        }
    }

    /** Audits a code-free handover by an authorized branch supervisor in the order transaction. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void recordSupervisorHandover(long orderId, boolean delivered, String reason) {
        final long started =
                MethodTiming.start(
                        DeliveryDispatchPilotService.class,
                        "recordSupervisorHandover(long,boolean,String)");
        try {
            staff.requirePermission(com.gokulsweets.restaurant.staff.PermissionName.BRANCH_MANAGE);
            String detail = reason == null ? "" : reason.trim();
            if (detail.isEmpty() || detail.length() > 240)
                throw new IllegalArgumentException(
                        "Enter a handover exception reason of up to 240 characters.");
            jdbc.update(
                    """
INSERT INTO delivery_operations_audit(branch_id,order_id,actor_id,action,reason)
SELECT branch_id,id,?,?,? FROM orders WHERE id=?
""",
                    staff.getCurrentStaff().getId(),
                    delivered ? "MANUAL_DELIVERY_OVERRIDE" : "MANUAL_PICKUP_OVERRIDE",
                    detail,
                    orderId);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryDispatchPilotService.class,
                    "recordSupervisorHandover(long,boolean,String)");
        }
    }

    /**
     * Records transition.
     *
     * @param orderId the order id
     * @param state the state
     */
    @Transactional
    public void recordTransition(long orderId, String state) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryDispatchPilotService.class, "recordTransition(long,String)");
        try {
            if (!flags.isDeliveryDispatchPilot()) return;
            if ("DELIVERED".equals(state)
                    && Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS(SELECT 1 FROM delivery_partner_fallback WHERE"
                                            + " order_id=? AND state='DELIVERED')",
                                    Boolean.class,
                                    orderId))) return;
            lockTripForCompletion(orderId);
            jdbc.update(
                    "UPDATE delivery_pilot_assignments SET state = ?, updated_at ="
                            + " CURRENT_TIMESTAMP WHERE order_id = ?",
                    state,
                    orderId);
            if ("DISPATCHED".equals(state) || "DELIVERED".equals(state)) {
                jdbc.update(
                        """
INSERT INTO delivery_custody_events(order_id,state,rider_id,trip_id)
SELECT order_id,state,rider_id,trip_id FROM delivery_pilot_assignments WHERE order_id=?
ON CONFLICT(order_id,state) DO NOTHING
""",
                        orderId);
            }
            if ("DISPATCHED".equals(state)) {
                jdbc.update(
                        """
UPDATE delivery_trips t SET state='IN_PROGRESS',updated_at=clock_timestamp()
FROM delivery_pilot_assignments a WHERE a.order_id=? AND a.trip_id=t.id AND t.state='ACCEPTED'
""",
                        orderId);
            } else if ("DELIVERED".equals(state)) {
                jdbc.update(
                        "UPDATE delivery_trip_stops SET active=false WHERE order_id=? AND active",
                        orderId);
                jdbc.update(
                        """
UPDATE delivery_trips t SET state='COMPLETED',updated_at=clock_timestamp()
FROM delivery_pilot_assignments a WHERE a.order_id=? AND a.trip_id=t.id AND t.state='IN_PROGRESS'
AND NOT EXISTS(SELECT 1 FROM delivery_trip_stops s WHERE s.trip_id=t.id AND s.active)
""",
                        orderId);
            }
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryDispatchPilotService.class,
                    "recordTransition(long,String)");
        }
    }

    /** Checks whether a partner booking still owns or is awaiting custody of the order. */
    private boolean hasActivePartnerBooking(long orderId) {
        final long started =
                MethodTiming.start(
                        DeliveryDispatchPilotService.class, "hasActivePartnerBooking(long)");
        try {
            return Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT EXISTS(SELECT 1 FROM delivery_partner_fallback
WHERE order_id=? AND state IN ('UNCERTAIN','CONFIRMED','COLLECTED'))
""",
                            Boolean.class,
                            orderId));
        } finally {
            MethodTiming.finish(
                    started, DeliveryDispatchPilotService.class, "hasActivePartnerBooking(long)");
        }
    }

    /**
     * Locks the assigned trip before touching any stop or assignment row, using the same order as
     * ETA refresh.
     */
    public void lockTripForCompletion(long orderId) {
        final long started =
                MethodTiming.start(
                        DeliveryDispatchPilotService.class, "lockTripForCompletion(long)");
        try {
            jdbc.queryForList(
                    """
SELECT t.id FROM delivery_trips t JOIN delivery_pilot_assignments a ON a.trip_id=t.id
WHERE a.order_id=? FOR UPDATE OF t
""",
                    UUID.class,
                    orderId);
        } finally {
            MethodTiming.finish(
                    started, DeliveryDispatchPilotService.class, "lockTripForCompletion(long)");
        }
    }

    /**
     * Returns exception information for delivery dispatch pilot.
     *
     * <p>Reads {@code orders}.
     *
     * <p>Writes {@code delivery_dispatch_exceptions}, {@code delivery_pilot_assignments}.
     *
     * @param branchId the branch id supplied to this method
     * @param orderId the order id supplied to this method
     * @param reason the reason supplied to this method
     * @param detail the detail supplied to this method
     * @param contacted the contacted supplied to this method
     * @throws IllegalArgumentException when the method rejects the request with {@code Choose a
     *     reason and explain the issue.}
     * @throws IllegalStateException when the method rejects the request with {@code Delivery
     *     exception is unavailable for this order.}
     */
    @Transactional
    public void exception(
            long branchId, long orderId, String reason, String detail, boolean contacted) {
        final long started =
                MethodTiming.start(
                        DeliveryDispatchPilotService.class,
                        "exception(long,long,String,String,boolean)");
        try {
            exception(branchId, orderId, reason, detail, contacted, null);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryDispatchPilotService.class,
                    "exception(long,long,String,String,boolean)");
        }
    }

    /**
     * Records an exception and optionally verifies that the reviewed single rider still holds the
     * order.
     */
    @Transactional
    public void exception(
            long branchId,
            long orderId,
            String reason,
            String detail,
            boolean contacted,
            Long expectedRider) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryDispatchPilotService.class,
                        "exception(long,long,String,String,boolean,Long)");
        try {
            requireBranch(branchId);
            if (!List.of(
                                    "RIDER_NO_SHOW",
                                    "BAD_ROADS",
                                    "MISSING_ADDRESS",
                                    "FOOD_READY_EARLY",
                                    "NO_SIGNAL",
                                    "FAILED_HANDOFF",
                                    "OTHER")
                            .contains(reason)
                    || detail == null
                    || detail.isBlank()
                    || detail.length() > 300)
                throw new IllegalArgumentException("Choose a reason and explain the issue.");
            if ("RIDER_NO_SHOW".equals(reason) && expectedRider == null) {
                var grouped =
                        jdbc.queryForList(
                                """
SELECT t.id FROM delivery_trips t JOIN delivery_pilot_assignments a ON a.trip_id=t.id
JOIN orders o ON o.id=a.order_id WHERE o.id=? AND o.branch_id=? AND o.order_status='READY_FOR_DELIVERY'
AND t.branch_id=? AND t.state='ACCEPTED' AND a.state='ASSIGNED'
""",
                                UUID.class,
                                orderId,
                                branchId,
                                branchId);
                if (!grouped.isEmpty()) trips.cancel(branchId, grouped.getFirst());
            }
            var statuses =
                    jdbc.query(
                            "SELECT order_status FROM orders WHERE id = ? AND branch_id = ? AND"
                                    + " fulfillment_type = 'DELIVERY' FOR UPDATE",
                            (rs, row) -> rs.getString(1),
                            orderId,
                            branchId);
            if (statuses.isEmpty()
                    || !List.of("READY_FOR_DELIVERY", "OUT_FOR_DELIVERY")
                            .contains(statuses.getFirst()))
                throw new IllegalStateException(
                        "Delivery exception is unavailable for this order.");
            if (expectedRider != null
                    && (!"RIDER_NO_SHOW".equals(reason)
                            || !"READY_FOR_DELIVERY".equals(statuses.getFirst())
                            || !Boolean.TRUE.equals(
                                    jdbc.queryForObject(
                                            """
SELECT EXISTS(SELECT 1 FROM delivery_pilot_assignments
WHERE order_id=? AND rider_id=? AND state='ASSIGNED' AND trip_id IS NULL)
""",
                                            Boolean.class,
                                            orderId,
                                            expectedRider)))) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT,
                        "The rider assignment changed. Refresh before releasing it.");
            }
            jdbc.update(
                    "INSERT INTO delivery_dispatch_exceptions(order_id, reason, detail,"
                            + " customer_contacted) VALUES (?, ?, ?, ?)",
                    orderId,
                    reason,
                    detail.trim(),
                    contacted);
            if (statuses.getFirst().equals("READY_FOR_DELIVERY") && reason.equals("RIDER_NO_SHOW"))
                jdbc.update(
                        "UPDATE delivery_pilot_assignments SET state = 'EXCEPTION', outcome = ?,"
                            + " updated_at = CURRENT_TIMESTAMP WHERE order_id = ? AND trip_id IS"
                            + " NULL",
                        reason,
                        orderId);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryDispatchPilotService.class,
                    "exception(long,long,String,String,boolean,Long)");
        }
    }

    /**
     * Completes delivery dispatch pilot data.
     *
     * <p>Reads {@code orders}.
     *
     * <p>Writes {@code delivery_pilot_assignments}.
     *
     * @param branchId the branch id supplied to this method
     * @param orderId the order id supplied to this method
     * @param actualJourneyCost the actual journey cost supplied to this method
     * @param outcome the outcome supplied to this method
     * @throws IllegalArgumentException when the method rejects the request with {@code Actual
     *     journey cost and outcome are required.}
     * @throws IllegalStateException when the method rejects the request with {@code Only a
     *     delivered trip can record an outcome.}
     */
    @Transactional
    public void complete(
            long branchId, long orderId, BigDecimal actualJourneyCost, String outcome) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryDispatchPilotService.class,
                        "complete(long,long,BigDecimal,String)");
        try {
            requireBranch(branchId);
            if (actualJourneyCost == null
                    || actualJourneyCost.signum() < 0
                    || outcome == null
                    || outcome.isBlank()
                    || outcome.length() > 120)
                throw new IllegalArgumentException("Actual journey cost and outcome are required.");
            int updated =
                    jdbc.update(
                            """
UPDATE delivery_pilot_assignments a SET actual_journey_cost = ?, outcome = ?, updated_at = CURRENT_TIMESTAMP
FROM orders o WHERE a.order_id = o.id AND o.id = ? AND o.branch_id = ?
  AND o.order_status = 'DELIVERED' AND a.state = 'DELIVERED'
""",
                            actualJourneyCost,
                            outcome.trim(),
                            orderId,
                            branchId);
            if (updated != 1)
                throw new IllegalStateException("Only a delivered trip can record an outcome.");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryDispatchPilotService.class,
                    "complete(long,long,BigDecimal,String)");
        }
    }

    /**
     * Requires branch.
     *
     * @param branchId the branch id
     */
    private void requireBranch(long branchId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryDispatchPilotService.class, "requireBranch(long)");
        try {
            if (!flags.isDeliveryDispatchPilot() || !flags.isDeliveryEconomics())
                throw new IllegalStateException(
                        "Pilot dispatch requires approved delivery economics.");
            staff.requireBranchAccess(branchId);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryDispatchPilotService.class,
                    "requireBranch(long)");
        }
    }
}
