package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.PermissionName;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** Plans, reserves and accepts branch-scoped multi-stop delivery trips. */
@Service
@RequiredArgsConstructor
public class DeliveryTrips {
    private final JdbcTemplate jdbc;
    private final StaffAuthorizationService staff;
    private final RiderDevices devices;
    private final TripOptimizer optimizer;
    private final DispatchTravelMatrix routing;
    private final TransactionTemplate transactions;
    private final EnhancementProperties flags;
    private final DeliveryTripPickupCodes pickupCodes;

    @Value("${gokul.delivery.trips.enabled:false}")
    private boolean enabled;

    @Value("${gokul.delivery.trips.max-ready-hold-minutes:10}")
    private int holdMinutes;

    @Value("${gokul.delivery.trips.package-capacity:12}")
    private int capacity;

    @Value("${gokul.delivery.trips.predictive-hold:false}")
    private boolean predictive;

    @Value("${gokul.delivery.trips.predictive-wait-minutes:2}")
    private int predictiveWaitMinutes;

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    /** Planned trip and reason that estimates cannot be automatically offered. */
    public record Proposal(
            TripOptimizer.Plan plan,
            boolean roadBased,
            boolean canOffer,
            List<Long> deferred,
            List<Long> attention,
            boolean revisionPossible) {}

    /** Internal page metadata; only a committed dispatch attempt may change its cursor. */
    private record PlanningPage(
            Proposal proposal, boolean scanMore, Map<Long, PickupPosition> positions) {}

    /** Coordinates used by the routing matrix, or branch return for an occupied rider. */
    private record PickupPosition(
            DispatchTravelMatrix.Point origin,
            DispatchTravelMatrix.Point position,
            boolean returning) {}

    /** Travel forecast calculated outside the order and rider locks. */
    private record PickupForecast(PickupPosition position, long seconds, long metres) {}

    /** A live trip displayed by the branch desk and rider workspace. */
    public record TripView(
            UUID id,
            long riderId,
            String rider,
            String state,
            long departure,
            long returnAt,
            long metres,
            double cost,
            double payout,
            long expiresAt,
            List<StopView> stops,
            UUID revisionOf,
            boolean liveRoadForecast) {}

    /** Order reference and authorized destination for a trip stop. */
    public record StopView(
            long orderId,
            String orderNumber,
            String state,
            int sequence,
            long eta,
            String address,
            String customerPhone,
            Double latitude,
            Double longitude,
            LocalTime preferredArrival) {
        /** Creates a stop summary with no rider contact information. */
        public StopView(
                long orderId,
                String orderNumber,
                String state,
                int sequence,
                long eta,
                String address) {
            this(orderId, orderNumber, state, sequence, eta, address, null, null, null, null);
        }
    }

    /** The rider's branch code and order labels physically checked by branch staff. */
    public record PickupManifest(String code, List<String> orderNumbers) {}

    /** Live trip sample for remaining-route ETA refresh. */
    private record RunningTrip(
            UUID id,
            DispatchTravelMatrix.Point position,
            DispatchTravelMatrix.Point origin,
            OffsetDateTime locationAt,
            OffsetDateTime tripUpdatedAt) {}

    /** Remaining active destination. */
    private record RunningStop(long id, DispatchTravelMatrix.Point point, long earliest) {}

    /** Internal immutable planning state. */
    private record Candidate(
            long id,
            long window,
            long zone,
            long ready,
            long earliest,
            long deadline,
            int units,
            DispatchTravelMatrix.Point point,
            String state) {}

    private final java.util.concurrent.ConcurrentHashMap<Long, Integer> candidateOffsets =
            new java.util.concurrent.ConcurrentHashMap<>();

    // Fixed stripes bound lock memory even if invalid or retired branch IDs are requested.
    private final java.util.concurrent.locks.ReentrantLock[] dispatchLocks =
            java.util.stream.IntStream.range(0, 64)
                    .mapToObj(ignored -> new java.util.concurrent.locks.ReentrantLock())
                    .toArray(java.util.concurrent.locks.ReentrantLock[]::new);

    // Per-stripe monotonic cooldown bounds explicit routing requests without retaining rider IDs.
    private final long[] nextPullNanos = new long[dispatchLocks.length];

    /** Internal immutable planning state. */
    private record RiderRow(long id, Double lat, Double lon, Long returnAt, double earnings) {}

    /** Enforces feature flags and branch-scoped dispatch permission. */
    private void authorize(long branch, boolean writes) {
        final long started = MethodTiming.start(DeliveryTrips.class, "authorize(long,boolean)");
        try {
            requireEnabled();
            staff.requireBranchAccess(branch);
            staff.requirePermission(
                    writes ? PermissionName.ORDER_DISPATCH_DELIVERY : PermissionName.ORDER_VIEW);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "authorize(long,boolean)");
        }
    }

    /** Exposes the configured pilot gate. */
    public boolean available() {
        final long started = MethodTiming.start(DeliveryTrips.class, "available()");
        try {
            return enabled && flags.isDeliveryDispatchPilot() && flags.isDeliveryEconomics();
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "available()");
        }
    }

    /** Checks the trip feature gate independently of browser authentication. */
    private void requireEnabled() {
        final long started = MethodTiming.start(DeliveryTrips.class, "requireEnabled()");
        try {
            if (!available()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "requireEnabled()");
        }
    }

    /** Builds a fresh preview from live branch orders, device presence and routing data. */
    public Proposal preview(long branch) {
        final long started = MethodTiming.start(DeliveryTrips.class, "preview(long)");
        try {
            authorize(branch, false);
            return plan(branch, null, candidateOffsets.getOrDefault(branch, 0)).proposal();
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "preview(long)");
        }
    }

    /** Optimizes and persists bounded offers after fresh revalidation in a short transaction. */
    public List<UUID> offer(long branch) {
        final long started = MethodTiming.start(DeliveryTrips.class, "offer(long)");
        try {
            authorize(branch, true);
            return offerBranch(branch);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "offer(long)");
        }
    }

    /** Branch offer mode and the shared scheduler prerequisite. */
    public record OfferRollout(boolean automated, boolean schedulerEnabled) {}

    @Value("${gokul.delivery.trips.auto-enabled:false}")
    private boolean automatic;

    /** Reads the branch rollout after verifying staff can view dispatch. */
    public OfferRollout offerRollout(long branch) {
        long started = MethodTiming.start(DeliveryTrips.class, "offerRollout(long)");
        try {
            authorize(branch, false);
            return new OfferRollout(automatedAtBranch(branch), automatic);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "offerRollout(long)");
        }
    }

    /**
     * Records a branch supervisor's device and routing review or returns the branch to shadow.
     * Under the same lock used for committing offers, refuses a reviewed mode that another
     * supervisor has changed. Existing reservations and trips remain intact.
     */
    @org.springframework.transaction.annotation.Transactional
    public OfferRollout changeOfferRollout(
            long branch, boolean enabled, String reviewNote, Boolean expectedAutomated) {
        long started =
                MethodTiming.start(
                        DeliveryTrips.class, "changeOfferRollout(long,boolean,String,Boolean)");
        try {
            authorize(branch, true);
            staff.requirePermission(PermissionName.BRANCH_MANAGE);
            String note = reviewNote == null ? "" : reviewNote.strip();
            if (note.isEmpty() || note.length() > 240)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Enter a review or rollback reason.");
            jdbc.query(
                    "SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
                    rs -> {},
                    "dispatch-trip:" + branch);
            if (expectedAutomated != null && expectedAutomated != automatedAtBranch(branch))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Branch mode changed. Review the current mode.");
            jdbc.update(
                    """
INSERT INTO delivery_branch_offer_rollout(branch_id,automated,review_note,updated_by)
VALUES (?,?,?,?)
ON CONFLICT(branch_id) DO UPDATE SET automated=excluded.automated,review_note=excluded.review_note,
    updated_by=excluded.updated_by,updated_at=clock_timestamp()
""",
                    branch,
                    enabled,
                    note,
                    staff.getCurrentStaff().getId());
            return new OfferRollout(enabled, automatic);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryTrips.class,
                    "changeOfferRollout(long,boolean,String,Boolean)");
        }
    }

    /** An unreviewed branch has no automation permission. Call under the branch lock for writes. */
    private boolean automatedAtBranch(long branch) {
        long started = MethodTiming.start(DeliveryTrips.class, "automatedAtBranch(long)");
        try {
            return Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT EXISTS (SELECT 1 FROM delivery_branch_offer_rollout WHERE branch_id=? AND automated)
""",
                            Boolean.class,
                            branch));
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "automatedAtBranch(long)");
        }
    }

    /** Scheduler entry point. Shadow branches never reserve or revise trips. */
    public void offerAutomatically(long branch) {
        long started = MethodTiming.start(DeliveryTrips.class, "offerAutomatically(long)");
        try {
            if (automatic && automatedAtBranch(branch)) offerBranch(branch, true);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "offerAutomatically(long)");
        }
    }

    /** Manually computes and offers eligible trips without enabling the scheduler. */
    public List<UUID> offerBranch(long branch) {
        final long started = MethodTiming.start(DeliveryTrips.class, "offerBranch(long)");
        try {
            return offerBranch(branch, false);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "offerBranch(long)");
        }
    }

    /** Computes outside database locks, and rechecks automatic rollout at commit. */
    private List<UUID> offerBranch(long branch, boolean scheduled) {
        final long started = MethodTiming.start(DeliveryTrips.class, "offerBranch(long,boolean)");
        try {
            requireEnabled();
            // A branch has one local cursor owner at a time. The DB advisory and row locks
            // still protect reservations across instances and against manual operations.
            var lock = dispatchLocks[Math.floorMod(Long.hashCode(branch), dispatchLocks.length)];
            lock.lock();
            try {
                var revisions = reviseBranch(branch, scheduled);
                if (!revisions.isEmpty()) candidateOffsets.remove(branch);
                int offset = candidateOffsets.getOrDefault(branch, 0);
                var page = plan(branch, null, offset);
                var proposal = page.proposal();
                if (!proposal.canOffer() && !revisions.isEmpty()) return revisions;
                if (!proposal.canOffer())
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "Road routing is unavailable; verify route estimates before offering.");
                var offered =
                        transactions.execute(
                                status ->
                                        reserve(
                                                branch,
                                                proposal.plan().trips(),
                                                null,
                                                page.positions(),
                                                scheduled));
                // Successful reservations remove rows from this query. Restart from the earliest
                // deadline rather than applying an offset to a shifted result set.
                if (!offered.isEmpty()) candidateOffsets.remove(branch);
                else if (proposal.plan().trips().isEmpty()) {
                    if (page.scanMore()) candidateOffsets.put(branch, offset + 60);
                    else candidateOffsets.remove(branch);
                }
                var result = new ArrayList<>(revisions);
                result.addAll(offered);
                return List.copyOf(result);
            } finally {
                lock.unlock();
            }
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "offerBranch(long,boolean)");
        }
    }

    /**
     * A rider can request a fresh offer when the automatic queue is empty. The existing optimizer
     * and reservation transaction still decide whether the work is feasible. Do not accept on the
     * rider's behalf: a reviewed offer has the usual expiry and consent.
     */
    public boolean findAvailableOffer(String bearer) {
        final long started = MethodTiming.start(DeliveryTrips.class, "findAvailableOffer(String)");
        try {
            requireEnabled();
            var rider = devices.workspace(bearer);
            long branch = rider.branchId();
            if (!automatic || !automatedAtBranch(branch))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Self-service offers are not enabled for this branch.");
            if (!"ACTIVE".equals(rider.shift()) || !"FRESH".equals(rider.locationStatus()))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Go online with a fresh location to find deliveries.");
            int stripe = Math.floorMod(Long.hashCode(branch), dispatchLocks.length);
            var lock = dispatchLocks[stripe];
            // Never queue an unbounded number of expensive route computations behind the scheduler.
            if (!lock.tryLock()) return false;
            try {
                // Existing work is already visible in the workspace; do not reroute it.
                if (Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "SELECT EXISTS(SELECT 1 FROM delivery_trips WHERE rider_id=? AND"
                                        + " state IN ('OFFERED','ACCEPTED'))",
                                Boolean.class,
                                rider.riderId()))) return false;
                long now = System.nanoTime();
                if (nextPullNanos[stripe] != 0 && now - nextPullNanos[stripe] < 0) return false;
                nextPullNanos[stripe] = now + java.util.concurrent.TimeUnit.SECONDS.toNanos(3);
                // Look only at the caller's own eligible work. Limit each explicit request.
                for (int offset = 0; offset < 180; offset += 60) {
                    var page = plan(branch, null, offset, rider.riderId());
                    if (!page.proposal().canOffer()) return false;
                    if (!page.proposal().plan().trips().isEmpty()) {
                        var offered =
                                transactions.execute(
                                        status ->
                                                reserve(
                                                        branch,
                                                        page.proposal().plan().trips(),
                                                        null,
                                                        page.positions(),
                                                        true,
                                                        bearer));
                        return offered != null && !offered.isEmpty();
                    }
                    if (!page.scanMore()) return false;
                }
                return false;
            } finally {
                lock.unlock();
            }
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "findAvailableOffer(String)");
        }
    }

    /** Produces a rolling planning horizon with conservative readiness and live availability. */
    private PlanningPage plan(long branch, UUID replacement, int offset) {
        final long started = MethodTiming.start(DeliveryTrips.class, "plan(long,UUID,int)");
        try {
            return plan(branch, replacement, offset, null);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "plan(long,UUID,int)");
        }
    }

    /** For a rider-initiated request, restrict both the routing input and eligible candidates. */
    private PlanningPage plan(long branch, UUID replacement, int offset, Long requestedRider) {
        final long started = MethodTiming.start(DeliveryTrips.class, "plan(long,UUID,int,Long)");
        try {
            long now = Instant.now().getEpochSecond();
            var origin =
                    jdbc.query(
                            """
SELECT latitude,longitude FROM branches WHERE id=? AND active AND latitude IS NOT NULL AND longitude IS NOT NULL
""",
                            (rs, row) ->
                                    new DispatchTravelMatrix.Point(
                                            rs.getDouble(1), rs.getDouble(2)),
                            branch);
            if (origin.isEmpty())
                return new PlanningPage(
                        new Proposal(
                                new TripOptimizer.Plan(List.of(), List.of(), 0),
                                false,
                                false,
                                List.of(),
                                List.of(),
                                false),
                        false,
                        Map.of());
            long holdSeconds = Math.max(2, Math.min(60, holdMinutes)) * 60L;
            var attention =
                    jdbc.queryForList(
                            """
SELECT o.id FROM orders o JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id
LEFT JOIN delivery_order_points p ON p.order_id=o.id
LEFT JOIN paid_order_acceptance a ON a.order_id=o.id
WHERE o.branch_id=? AND o.order_status IN ('CONFIRMED','PREPARING','READY_FOR_DELIVERY')
AND (a.order_id IS NULL OR a.state='ACCEPTED')
AND NOT EXISTS(SELECT 1 FROM delivery_trip_stops s WHERE s.order_id=o.id AND s.active)
AND NOT EXISTS(SELECT 1 FROM delivery_pilot_assignments x WHERE x.order_id=o.id AND x.state IN ('ASSIGNED','DISPATCHED','DELIVERED'))
AND (p.order_id IS NULL OR (w.service_date+COALESCE(o.delivery_promise_end,w.ends_at)) AT TIME ZONE 'Asia/Kolkata' <=clock_timestamp()
 OR (o.order_status='READY_FOR_DELIVERY' AND (COALESCE(o.delivery_ready_at,o.updated_at) AT TIME ZONE 'Asia/Kolkata')+make_interval(secs=>?)<clock_timestamp()+interval '2 minutes'))
ORDER BY w.service_date,COALESCE(o.delivery_promise_end,w.ends_at),o.id LIMIT 100
""",
                            Long.class,
                            branch,
                            (double) holdSeconds);
            var orders =
                    jdbc.query(
                            """
SELECT o.id,w.id,z.id,o.order_status,p.latitude,p.longitude,
  extract(epoch FROM (CASE WHEN o.order_status='READY_FOR_DELIVERY' THEN COALESCE(o.delivery_ready_at,o.updated_at)
    ELSE GREATEST(COALESCE(o.estimated_ready_at,o.delivery_planned_ready_at,w.service_date+w.starts_at),
      (clock_timestamp() AT TIME ZONE 'Asia/Kolkata')+interval '3 minutes') END AT TIME ZONE 'Asia/Kolkata'))::bigint,
  extract(epoch FROM ((w.service_date+COALESCE(o.delivery_promise_end,w.ends_at)) AT TIME ZONE 'Asia/Kolkata'))::bigint,
  COALESCE((SELECT sum(GREATEST(i.quantity,COALESCE(ceil(i.weight_grams/500.0)::int,0))) FROM order_items i WHERE i.order_id=o.id),1)::int,
  extract(epoch FROM ((w.service_date+COALESCE(o.delivery_promise_start,w.starts_at)) AT TIME ZONE 'Asia/Kolkata'))::bigint
FROM orders o JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id
JOIN delivery_zones z ON z.id=w.zone_id JOIN delivery_order_points p ON p.order_id=o.id
LEFT JOIN paid_order_acceptance a ON a.order_id=o.id
WHERE o.branch_id=? AND o.order_status IN ('CONFIRMED','PREPARING','READY_FOR_DELIVERY')
  AND (a.order_id IS NULL OR a.state='ACCEPTED')
  AND z.branch_id=o.branch_id AND z.active AND NOT z.rider_paused AND NOT w.paused
  AND NOT EXISTS(SELECT 1 FROM delivery_partner_fallback f WHERE f.order_id=o.id AND f.state IN ('UNCERTAIN','CONFIRMED','COLLECTED'))
  AND (w.service_date+COALESCE(o.delivery_promise_start,w.starts_at)) <= (clock_timestamp() AT TIME ZONE 'Asia/Kolkata')+interval '60 minutes'
  AND (w.service_date+COALESCE(o.delivery_promise_end,w.ends_at)) AT TIME ZONE 'Asia/Kolkata'>clock_timestamp()+interval '2 minutes'
  AND (o.order_status<>'READY_FOR_DELIVERY' OR (COALESCE(o.delivery_ready_at,o.updated_at) AT TIME ZONE 'Asia/Kolkata')+make_interval(secs=>?)>=clock_timestamp()+interval '2 minutes')
  AND NOT EXISTS(SELECT 1 FROM delivery_trip_stops s WHERE s.order_id=o.id AND s.active AND s.trip_id IS DISTINCT FROM ?::uuid)
  AND NOT EXISTS(SELECT 1 FROM delivery_pilot_assignments a2 WHERE a2.order_id=o.id AND a2.state IN ('ASSIGNED','DISPATCHED','DELIVERED') AND (?::uuid IS NULL OR a2.trip_id IS DISTINCT FROM ?::uuid))
ORDER BY EXISTS(SELECT 1 FROM delivery_trip_stops s WHERE s.order_id=o.id AND s.trip_id=?::uuid) DESC,w.service_date,COALESCE(o.delivery_promise_end,w.ends_at),o.id LIMIT 60 OFFSET ?
""",
                            (rs, row) ->
                                    new Candidate(
                                            rs.getLong(1),
                                            rs.getLong(2),
                                            rs.getLong(3),
                                            rs.getLong(7),
                                            rs.getLong(10),
                                            rs.getLong(8),
                                            rs.getInt(9),
                                            new DispatchTravelMatrix.Point(
                                                    rs.getDouble(5), rs.getDouble(6)),
                                            rs.getString(4)),
                            branch,
                            (double) holdSeconds,
                            replacement,
                            replacement,
                            replacement,
                            replacement,
                            offset);
            int fetched = orders.size();
            var riders =
                    jdbc.query(
                            """
SELECT r.id,d.latitude,d.longitude,
(SELECT ceil(extract(epoch FROM max(t.return_at)))::bigint FROM delivery_trips t WHERE t.rider_id=r.id AND t.state='IN_PROGRESS'),
COALESCE((SELECT sum(t.estimated_payout) FROM delivery_trips t WHERE t.rider_id=r.id AND t.state IN ('COMPLETED','RESCUED')
   AND t.updated_at>clock_timestamp()-interval '8 hours'),0)
FROM delivery_pilot_riders r JOIN rider_devices d ON d.rider_id=r.id
WHERE r.branch_id=? AND r.active AND NOT d.revoked AND d.expires_at>clock_timestamp()
AND d.shift='ACTIVE' AND d.last_seen>clock_timestamp()-interval '2 minutes'
AND d.location_at>clock_timestamp()-interval '2 minutes' AND d.location_accuracy IS NOT NULL
AND (?::bigint IS NULL OR r.id=?)
AND (?::uuid IS NULL OR r.id=(SELECT rider_id FROM delivery_trips WHERE id=?::uuid AND state='ACCEPTED'))
AND NOT EXISTS(SELECT 1 FROM delivery_trips t WHERE t.rider_id=r.id AND t.state IN ('OFFERED','ACCEPTED') AND t.id IS DISTINCT FROM ?::uuid)
AND NOT EXISTS(SELECT 1 FROM delivery_pilot_assignments a WHERE a.rider_id=r.id AND a.trip_id IS NULL AND a.state IN ('ASSIGNED','DISPATCHED'))
ORDER BY r.id LIMIT 20
""",
                            (rs, row) ->
                                    new RiderRow(
                                            rs.getLong(1),
                                            rs.getObject(2, Double.class),
                                            rs.getObject(3, Double.class),
                                            rs.getObject(4, Long.class),
                                            rs.getDouble(5)),
                            branch,
                            requestedRider,
                            requestedRider,
                            replacement,
                            replacement,
                            replacement);
            // Predict only short discretionary waits, and never extend the absolute ready-hold
            // limit.
            List<Long> deferred = new ArrayList<>();
            if (predictive && replacement == null && requestedRider == null) {
                var retained = new ArrayList<Candidate>();
                for (var order : orders) {
                    boolean alone =
                            orders.stream()
                                    .noneMatch(
                                            other ->
                                                    other.id() != order.id()
                                                            && other.zone() == order.zone());
                    boolean likely = false;
                    long forecastWait =
                            Math.min(
                                    Math.max(0, predictiveWaitMinutes) * 60L,
                                    Math.max(0, holdSeconds - 180));
                    if (alone
                            && forecastWait > 0
                            && now < order.ready() + forecastWait
                            && order.deadline() - Math.max(now, order.ready())
                                    > forecastWait + 1800) {
                        Integer history =
                                jdbc.queryForObject(
                                        """
SELECT count(*) FROM orders o JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id
WHERE o.branch_id=? AND w.zone_id=? AND o.order_status='DELIVERED'
AND o.created_at>(clock_timestamp() AT TIME ZONE 'Asia/Kolkata')-interval '28 days'
AND abs(extract(hour from o.created_at)-extract(hour from clock_timestamp() AT TIME ZONE 'Asia/Kolkata'))<=1
""",
                                        Integer.class,
                                        branch,
                                        order.zone());
                        likely = history != null && history >= 12;
                    }
                    if (likely) deferred.add(order.id());
                    else retained.add(order);
                }
                orders = retained;
            }
            List<DispatchTravelMatrix.Point> points = new ArrayList<>(origin);
            List<TripOptimizer.Order> inputs = new ArrayList<>();
            for (var o : orders) {
                int point = points.size();
                points.add(o.point());
                inputs.add(
                        new TripOptimizer.Order(
                                o.id(),
                                o.ready(),
                                o.earliest(),
                                o.deadline(),
                                Math.max(2, Math.min(60, holdMinutes)) * 60L,
                                o.units(),
                                point));
            }
            // One bounded query instead of a round trip for each rider/order pair.
            Map<Long, Set<Long>> eligibility = new HashMap<>();
            if (!orders.isEmpty() && !riders.isEmpty()) {
                String orderIds =
                        orders.stream()
                                .map(o -> Long.toString(o.id()))
                                .collect(java.util.stream.Collectors.joining(",", "{", "}"));
                String riderIds =
                        riders.stream()
                                .map(r -> Long.toString(r.id()))
                                .collect(java.util.stream.Collectors.joining(",", "{", "}"));
                jdbc.query(
                        """
SELECT v.rider_id,o.id FROM orders o JOIN delivery_rider_availability v ON v.window_id=o.delivery_window_id AND v.available
WHERE o.branch_id=? AND o.id=ANY(?::bigint[]) AND v.rider_id=ANY(?::bigint[])
AND NOT EXISTS(SELECT 1 FROM delivery_trip_stops s JOIN delivery_trips t ON t.id=s.trip_id
WHERE s.order_id=o.id AND t.rider_id=v.rider_id AND t.state IN ('DECLINED','EXPIRED','CANCELLED')
AND t.updated_at>clock_timestamp()-interval '2 minutes'
AND NOT EXISTS(SELECT 1 FROM delivery_trips child WHERE child.revision_of=t.id AND NOT child.pending_revision
 AND child.state IN ('ACCEPTED','IN_PROGRESS','COMPLETED','CANCELLED','RESCUED'))
AND NOT ((t.pending_revision OR t.state IN ('DECLINED','EXPIRED')) AND EXISTS(
 SELECT 1 FROM delivery_trip_stops committed WHERE committed.trip_id=t.revision_of AND committed.order_id=s.order_id)))
""",
                        rs -> {
                            eligibility
                                    .computeIfAbsent(rs.getLong(1), ignored -> new HashSet<>())
                                    .add(rs.getLong(2));
                        },
                        branch,
                        orderIds,
                        riderIds);
            }
            List<TripOptimizer.Rider> available = new ArrayList<>();
            Map<Long, PickupPosition> positions = new HashMap<>();
            for (var r : riders) {
                if (r.lat() == null || r.lon() == null) continue;
                Set<Long> eligible = eligibility.getOrDefault(r.id(), Set.of());
                if (eligible.isEmpty()) continue;
                // A dispatched rider can be reserved for a future pickup only after its planned
                // return.
                if (r.returnAt() != null && r.returnAt() <= now) continue;
                int point = 0;
                long availableAt = now;
                if (r.returnAt() != null) availableAt = r.returnAt();
                else {
                    point = points.size();
                    points.add(new DispatchTravelMatrix.Point(r.lat(), r.lon()));
                }
                positions.put(
                        r.id(),
                        new PickupPosition(
                                origin.getFirst(), points.get(point), r.returnAt() != null));
                available.add(
                        new TripOptimizer.Rider(
                                r.id(),
                                availableAt,
                                point,
                                Math.max(1, capacity),
                                eligible,
                                r.earnings()));
            }
            if (inputs.isEmpty() || available.isEmpty()) {
                var unserved = inputs.stream().map(TripOptimizer.Order::id).toList();
                var needsAttention = new ArrayList<>(attention);
                needsAttention.addAll(unserved);
                return new PlanningPage(
                        new Proposal(
                                new TripOptimizer.Plan(List.of(), unserved, 0),
                                false,
                                true,
                                List.copyOf(deferred),
                                List.copyOf(needsAttention),
                                replacement == null && hasRevisionCandidates(branch)),
                        fetched == 60 && !riders.isEmpty(),
                        Map.copyOf(positions));
            }
            var matrix = routing.compute(points, branch);
            var mandatory =
                    replacement == null
                            ? Set.<Long>of()
                            : new HashSet<>(
                                    jdbc.queryForList(
                                            "SELECT order_id FROM delivery_trip_stops WHERE"
                                                    + " trip_id=? AND active",
                                            Long.class,
                                            replacement));
            var selection =
                    optimizer.selectCandidates(inputs, available, matrix.matrix(), now, mandatory);
            var plan = selection.plan();
            var needsAttention = new ArrayList<>(attention);
            inputs.stream()
                    .filter(o -> !selection.feasibleIds().contains(o.id()))
                    .map(TripOptimizer.Order::id)
                    .forEach(needsAttention::add);
            var selectedIds =
                    selection.selected().stream()
                            .map(TripOptimizer.Order::id)
                            .collect(java.util.stream.Collectors.toSet());
            inputs.stream()
                    .map(TripOptimizer.Order::id)
                    .filter(id -> selection.feasibleIds().contains(id) && !selectedIds.contains(id))
                    .forEach(deferred::add);
            return new PlanningPage(
                    new Proposal(
                            plan,
                            matrix.roadBased(),
                            matrix.canOffer(),
                            List.copyOf(deferred),
                            List.copyOf(needsAttention),
                            replacement == null && hasRevisionCandidates(branch)),
                    fetched == 60 && !available.isEmpty(),
                    Map.copyOf(positions));
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "plan(long,UUID,int,Long)");
        }
    }

    /** Indicates that accepted trips may be expanded through an explicit new offer. */
    private boolean hasRevisionCandidates(long branch) {
        final long started = MethodTiming.start(DeliveryTrips.class, "hasRevisionCandidates(long)");
        try {
            return Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT EXISTS(SELECT 1 FROM delivery_trips t WHERE t.branch_id=? AND t.state='ACCEPTED'
AND t.depart_at>clock_timestamp()+interval '60 seconds' AND NOT EXISTS(SELECT 1 FROM delivery_trips rev WHERE rev.revision_of=t.id AND rev.pending_revision AND rev.state='OFFERED')
AND (SELECT count(*) FROM delivery_trip_stops s WHERE s.trip_id=t.id AND s.active)<3)
""",
                            Boolean.class,
                            branch));
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "hasRevisionCandidates(long)");
        }
    }

    /**
     * Considers expanding accepted, uncollected trips before assigning their compatible new orders
     * elsewhere.
     */
    private List<UUID> reviseBranch(long branch, boolean scheduled) {
        final long started = MethodTiming.start(DeliveryTrips.class, "reviseBranch(long,boolean)");
        try {
            var candidates =
                    jdbc.queryForList(
                            """
SELECT t.id FROM delivery_trips t WHERE t.branch_id=? AND t.state='ACCEPTED'
AND t.depart_at>clock_timestamp()+interval '60 seconds' AND NOT EXISTS(SELECT 1 FROM delivery_trips rev WHERE rev.revision_of=t.id AND rev.pending_revision AND rev.state='OFFERED')
AND (SELECT count(*) FROM delivery_trip_stops s WHERE s.trip_id=t.id AND s.active)<3
AND EXISTS(SELECT 1 FROM orders o JOIN delivery_order_points p ON p.order_id=o.id
  JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id
  WHERE o.branch_id=t.branch_id AND o.order_status IN ('CONFIRMED','PREPARING','READY_FOR_DELIVERY')
  AND NOT EXISTS(SELECT 1 FROM delivery_trip_stops s WHERE s.order_id=o.id AND s.active)
  AND NOT EXISTS(SELECT 1 FROM delivery_pilot_assignments a WHERE a.order_id=o.id AND a.state IN ('ASSIGNED','DISPATCHED','DELIVERED'))
  AND (w.service_date+COALESCE(o.delivery_promise_start,w.starts_at)) <= (clock_timestamp() AT TIME ZONE 'Asia/Kolkata')+interval '60 minutes')
ORDER BY t.depart_at LIMIT 5
""",
                            UUID.class,
                            branch);
            var revisions = new ArrayList<UUID>();
            for (UUID old : candidates) {
                var page = plan(branch, old, 0);
                var proposal = page.proposal();
                if (!proposal.canOffer() || proposal.plan().trips().size() != 1) continue;
                var next = proposal.plan().trips().getFirst();
                var oldOrders =
                        jdbc.queryForList(
                                "SELECT order_id FROM delivery_trip_stops WHERE trip_id=? AND"
                                        + " active",
                                Long.class,
                                old);
                var added =
                        new HashSet<>(
                                next.stops().stream().map(TripOptimizer.Stop::orderId).toList());
                added.removeAll(oldOrders);
                if (oldOrders.isEmpty() || added.isEmpty()) continue;
                // Compare with the remaining fleet's normal plan. Never break an unrelated
                // multi-stop route merely to expand this rider's existing commitment.
                var baseline = plan(branch, null, 0).proposal();
                if (!baseline.canOffer()) continue;
                double alternativeCost = 0;
                boolean mixed = false;
                var covered = new HashSet<Long>();
                for (var alternative : baseline.plan().trips()) {
                    var ids =
                            alternative.stops().stream().map(TripOptimizer.Stop::orderId).toList();
                    if (ids.stream().noneMatch(added::contains)) continue;
                    if (!added.containsAll(ids)) {
                        mixed = true;
                        break;
                    }
                    covered.addAll(ids);
                    alternativeCost += alternative.cost();
                }
                if (mixed) continue;
                double oldCost =
                        jdbc.queryForObject(
                                "SELECT estimated_cost FROM delivery_trips WHERE id=?",
                                Double.class,
                                old);
                if (covered.containsAll(added) && next.cost() - oldCost >= alternativeCost)
                    continue;
                var revised =
                        transactions.execute(
                                status -> {
                                    // Same global lock ordering as reserve/cancel/dispatch.
                                    jdbc.query(
                                            "SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
                                            rs -> {},
                                            "dispatch-trip:" + branch);
                                    var oldIds =
                                            jdbc.queryForList(
                                                    "SELECT order_id FROM delivery_trip_stops WHERE"
                                                        + " trip_id=? AND active ORDER BY order_id",
                                                    Long.class,
                                                    old);
                                    var nextIds =
                                            next.stops().stream()
                                                    .map(TripOptimizer.Stop::orderId)
                                                    .sorted()
                                                    .toList();
                                    if (oldIds.isEmpty()
                                            || nextIds.size() <= oldIds.size()
                                            || !nextIds.containsAll(oldIds)) return List.<UUID>of();
                                    for (long id : nextIds)
                                        jdbc.queryForList(
                                                "SELECT id FROM orders WHERE id=? FOR UPDATE",
                                                Long.class,
                                                id);
                                    jdbc.queryForList(
                                            "SELECT id FROM delivery_pilot_riders WHERE id=? FOR"
                                                    + " UPDATE",
                                            Long.class,
                                            next.riderId());
                                    var oldState =
                                            jdbc.queryForList(
                                                    """
SELECT id FROM delivery_trips WHERE id=? AND branch_id=? AND rider_id=? AND state='ACCEPTED'
AND depart_at>clock_timestamp()+interval '60 seconds' FOR UPDATE
""",
                                                    UUID.class,
                                                    old,
                                                    branch,
                                                    next.riderId());
                                    if (oldState.isEmpty()) return List.<UUID>of();
                                    // Reserve only the new stops. The original stays accepted until
                                    // consent.
                                    var offers =
                                            reserve(
                                                    branch,
                                                    List.of(next),
                                                    old,
                                                    page.positions(),
                                                    scheduled);
                                    if (offers.isEmpty()) {
                                        status.setRollbackOnly();
                                        return List.<UUID>of();
                                    }
                                    jdbc.update(
                                            "INSERT INTO delivery_trip_events(trip_id,kind,detail)"
                                                    + " VALUES (?,'REVISED',?)",
                                            offers.getFirst(),
                                            "Proposed expansion of an accepted itinerary; rider"
                                                    + " confirmation required.");
                                    return offers;
                                });
                revisions.addAll(revised);
            }
            return List.copyOf(revisions);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "reviseBranch(long,boolean)");
        }
    }

    /** Persists offers atomically, validating the exact pickup coordinates used by routing. */
    private List<UUID> reserve(
            long branch,
            List<TripOptimizer.Trip> plans,
            UUID original,
            Map<Long, PickupPosition> positions,
            boolean scheduled) {
        final long started =
                MethodTiming.start(
                        DeliveryTrips.class,
                        "reserve(long,List<TripOptimizer.Trip>,UUID,Map<Long,PickupPosition>,boolean)");
        try {
            return reserve(branch, plans, original, positions, scheduled, null);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryTrips.class,
                    "reserve(long,List<TripOptimizer.Trip>,UUID,Map<Long,PickupPosition>,boolean)");
        }
    }

    /** Revalidates a requesting rider under the reservation locks before persisting a new offer. */
    private List<UUID> reserve(
            long branch,
            List<TripOptimizer.Trip> plans,
            UUID original,
            Map<Long, PickupPosition> positions,
            boolean scheduled,
            String riderBearer) {
        final long started =
                MethodTiming.start(
                        DeliveryTrips.class,
                        "reserve(long,List<TripOptimizer.Trip>,UUID,Map<Long,PickupPosition>,boolean,String)");
        try {
            List<UUID> offered = new ArrayList<>();
            // Serialize optimizers on the branch; order and rider locks protect manual and
            // cross-branch actions.
            jdbc.query(
                    "SELECT pg_advisory_xact_lock(hashtextextended(?,0))",
                    rs -> {},
                    "dispatch-trip:" + branch);
            if (scheduled && !automatedAtBranch(branch)) return List.of();
            // Acquire all order locks before any rider locks across the entire plan.
            for (long id :
                    plans.stream()
                            .flatMap(t -> t.stops().stream())
                            .map(TripOptimizer.Stop::orderId)
                            .distinct()
                            .sorted()
                            .toList())
                jdbc.queryForList("SELECT id FROM orders WHERE id=? FOR UPDATE", Long.class, id);
            for (long rider :
                    plans.stream().map(TripOptimizer.Trip::riderId).distinct().sorted().toList())
                jdbc.queryForList(
                        "SELECT id FROM delivery_pilot_riders WHERE id=? FOR UPDATE",
                        Long.class,
                        rider);
            // The phone may have signed out, been replaced or gone off duty during routing.
            // Verify its current credential while holding the roster locks used by enrollment.
            if (riderBearer != null) {
                var current = devices.workspace(riderBearer);
                if (current.branchId() != branch
                        || !"ACTIVE".equals(current.shift())
                        || !"FRESH".equals(current.locationStatus())
                        || plans.stream().anyMatch(plan -> plan.riderId() != current.riderId()))
                    return List.of();
            }
            for (var plan : plans) {
                if (jdbc.queryForList(
                                "SELECT id FROM delivery_pilot_riders WHERE id=? AND branch_id=?"
                                        + " AND active FOR UPDATE",
                                Long.class,
                                plan.riderId(),
                                branch)
                        .isEmpty()) continue;
                if (!Objects.equals(
                        positions.get(plan.riderId()), pickupPosition(branch, plan.riderId())))
                    continue;
                if (!Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                """
SELECT EXISTS(SELECT 1 FROM rider_devices WHERE rider_id=? AND NOT revoked AND shift='ACTIVE'
  AND expires_at>clock_timestamp() AND last_seen>clock_timestamp()-interval '2 minutes'
  AND location_at>clock_timestamp()-interval '2 minutes' AND location_accuracy IS NOT NULL)
 AND NOT EXISTS(SELECT 1 FROM delivery_trips prev WHERE prev.rider_id=? AND prev.state='IN_PROGRESS' AND prev.return_at+make_interval(secs=>?)>to_timestamp(?))
""",
                                Boolean.class,
                                plan.riderId(),
                                plan.riderId(),
                                (double) TripOptimizer.PICKUP_BUFFER_SECONDS,
                                plan.departure()))) continue;
                if (Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                """
SELECT EXISTS(SELECT 1 FROM delivery_trips WHERE rider_id=? AND state IN ('OFFERED','ACCEPTED') AND id IS DISTINCT FROM ?::uuid)
OR EXISTS(SELECT 1 FROM delivery_pilot_assignments WHERE rider_id=? AND trip_id IS NULL AND state IN ('ASSIGNED','DISPATCHED'))
""",
                                Boolean.class,
                                plan.riderId(),
                                original,
                                plan.riderId()))) continue;
                boolean valid = true;
                for (var stop : plan.stops()) {
                    if (!Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    """
SELECT EXISTS(SELECT 1 FROM orders o JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id
 JOIN delivery_zones z ON z.id=w.zone_id JOIN delivery_rider_availability v ON v.window_id=w.id AND v.rider_id=? AND v.available
 LEFT JOIN paid_order_acceptance a ON a.order_id=o.id
 WHERE o.id=? AND o.branch_id=? AND z.branch_id=o.branch_id AND z.active AND NOT z.rider_paused AND NOT w.paused
 AND o.order_status IN ('CONFIRMED','PREPARING','READY_FOR_DELIVERY') AND (a.order_id IS NULL OR a.state='ACCEPTED')
 AND NOT EXISTS(SELECT 1 FROM delivery_partner_fallback f WHERE f.order_id=o.id AND f.state IN ('UNCERTAIN','CONFIRMED','COLLECTED'))
 AND (w.service_date+COALESCE(o.delivery_promise_end,w.ends_at)) AT TIME ZONE 'Asia/Kolkata'>=to_timestamp(?) AND (w.service_date+COALESCE(o.delivery_promise_start,w.starts_at)) AT TIME ZONE 'Asia/Kolkata'<=to_timestamp(?)
 AND (COALESCE(o.estimated_ready_at,o.delivery_planned_ready_at) IS NULL OR o.order_status='READY_FOR_DELIVERY'
      OR COALESCE(o.estimated_ready_at,o.delivery_planned_ready_at) AT TIME ZONE 'Asia/Kolkata'<=to_timestamp(?))
 AND (o.order_status<>'READY_FOR_DELIVERY' OR (COALESCE(o.delivery_ready_at,o.updated_at) AT TIME ZONE 'Asia/Kolkata')+make_interval(secs=>?)>=to_timestamp(?))
 AND NOT EXISTS(SELECT 1 FROM delivery_trip_stops s WHERE s.order_id=o.id AND s.active AND s.trip_id IS DISTINCT FROM ?::uuid)
 AND NOT EXISTS(SELECT 1 FROM delivery_pilot_assignments a WHERE a.order_id=o.id AND a.state<>'EXCEPTION' AND (?::uuid IS NULL OR a.trip_id IS DISTINCT FROM ?::uuid)))
""",
                                    Boolean.class,
                                    plan.riderId(),
                                    stop.orderId(),
                                    branch,
                                    stop.eta(),
                                    stop.eta(),
                                    plan.departure(),
                                    (double) (Math.max(2, Math.min(60, holdMinutes)) * 60L),
                                    plan.departure(),
                                    original,
                                    original,
                                    original))) {
                        valid = false;
                        break;
                    }
                }
                if (!valid || plan.departure() < Instant.now().getEpochSecond()) continue;
                UUID id = UUID.randomUUID();
                jdbc.update(
                        """
INSERT INTO delivery_trips(id,branch_id,rider_id,state,offer_expires_at,depart_at,return_at,distance_metres,estimated_cost,estimated_payout,revision_of,pending_revision)
VALUES (?,?,?,'OFFERED',clock_timestamp()+interval '45 seconds',to_timestamp(?),to_timestamp(?),?,?,?,?,?)
""",
                        id,
                        branch,
                        plan.riderId(),
                        plan.departure(),
                        plan.returnAt(),
                        plan.metres(),
                        java.math.BigDecimal.valueOf(plan.cost()),
                        java.math.BigDecimal.valueOf(plan.payout()),
                        original,
                        original != null);
                int sequence = 0;
                for (var stop : plan.stops())
                    jdbc.update(
                            """
INSERT INTO delivery_trip_stops(trip_id,order_id,sequence,eta,active)
VALUES (?,?,?,to_timestamp(?),NOT EXISTS(SELECT 1 FROM delivery_trip_stops WHERE trip_id=?::uuid AND order_id=? AND active))
""",
                            id,
                            stop.orderId(),
                            ++sequence,
                            stop.eta(),
                            original,
                            stop.orderId());
                jdbc.update(
                        "INSERT INTO delivery_trip_events(trip_id,kind,detail) VALUES"
                                + " (?,'OFFERED',?)",
                        id,
                        "Optimizer selected "
                                + plan.stops().size()
                                + " stops; estimated route "
                                + plan.metres()
                                + " m.");
                offered.add(id);
            }
            return List.copyOf(offered);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryTrips.class,
                    "reserve(long,List<TripOptimizer.Trip>,UUID,Map<Long,PickupPosition>,boolean,String)");
        }
    }

    /**
     * Locks the exact trip membership and re-reads it after locks, never dispatching a replacement
     * trip.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public List<StopView> lockForDispatch(long branch, UUID trip) {
        final long started = MethodTiming.start(DeliveryTrips.class, "lockForDispatch(long,UUID)");
        try {
            return lockForDispatch(branch, trip, null);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "lockForDispatch(long,UUID)");
        }
    }

    /**
     * Validates the checked package labels and rider code before cancelling revisions or moving
     * custody.
     */
    @Transactional(
            propagation = org.springframework.transaction.annotation.Propagation.MANDATORY,
            noRollbackFor =
                    com.gokulsweets.restaurant.order.service.PickupCodeRejectedException.class)
    public List<StopView> lockForDispatch(long branch, UUID trip, PickupManifest manifest) {
        final long started =
                MethodTiming.start(
                        DeliveryTrips.class, "lockForDispatch(long,UUID,PickupManifest)");
        try {
            authorize(branch, true);
            return lockVerifiedDispatch(branch, trip, manifest);
        } finally {
            MethodTiming.finish(
                    started, DeliveryTrips.class, "lockForDispatch(long,UUID,PickupManifest)");
        }
    }

    /** The device controller has already verified the staff branch and dispatch permission. */
    List<StopView> lockVerifiedDispatch(long branch, UUID trip, PickupManifest manifest) {
        final long started =
                MethodTiming.start(
                        DeliveryTrips.class, "lockVerifiedDispatch(long,UUID,PickupManifest)");
        try {
            return lockHandover(branch, trip, manifest, false, null);
        } finally {
            MethodTiming.finish(
                    started, DeliveryTrips.class, "lockVerifiedDispatch(long,UUID,PickupManifest)");
        }
    }

    /** Validates staff labels without moving custody, then issues the staff-only pickup proof. */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public DeliveryTripPickupCodes.PickupCode issueStaffPickup(
            long branch, UUID trip, PickupManifest manifest) {
        final long started =
                MethodTiming.start(
                        DeliveryTrips.class, "issueStaffPickup(long,UUID,PickupManifest)");
        try {
            if (manifest == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            if (lockHandover(branch, trip, manifest, true, null).isEmpty())
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Trip already dispatched.");
            return pickupCodes.issueStaff(trip);
        } finally {
            MethodTiming.finish(
                    started, DeliveryTrips.class, "issueStaffPickup(long,UUID,PickupManifest)");
        }
    }

    /**
     * Revalidates the current rider inside the order/rider/trip lock sequence before consuming
     * proof.
     */
    List<StopView> lockRiderPickup(String bearer, UUID trip, String code) {
        final long started =
                MethodTiming.start(DeliveryTrips.class, "lockRiderPickup(String,UUID,String)");
        try {
            var rider = devices.workspace(bearer);
            if (!Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            "SELECT EXISTS(SELECT 1 FROM delivery_trips WHERE id=? AND rider_id=?"
                                    + " AND branch_id=?)",
                            Boolean.class,
                            trip,
                            rider.riderId(),
                            rider.branchId())))
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            var manifest = new PickupManifest(code, List.of());
            return lockHandover(rider.branchId(), trip, manifest, false, bearer);
        } finally {
            MethodTiming.finish(
                    started, DeliveryTrips.class, "lockRiderPickup(String,UUID,String)");
        }
    }

    /** Shared transactional validation for both handover directions. */
    private List<StopView> lockHandover(
            long branch, UUID trip, PickupManifest manifest, boolean issuing, String riderBearer) {
        final long started =
                MethodTiming.start(
                        DeliveryTrips.class,
                        "lockHandover(long,UUID,PickupManifest,boolean,String)");
        try {
            requireEnabled();
            var ids =
                    jdbc.queryForList(
                            """
SELECT s.order_id FROM delivery_trip_stops s JOIN delivery_trips t ON t.id=s.trip_id
WHERE t.id=? AND t.branch_id=? ORDER BY s.order_id
""",
                            Long.class,
                            trip,
                            branch);
            if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            for (long id : ids)
                jdbc.queryForList("SELECT id FROM orders WHERE id=? FOR UPDATE", Long.class, id);
            jdbc.queryForList(
                    """
SELECT r.id FROM delivery_pilot_riders r JOIN delivery_trips t ON t.rider_id=r.id
WHERE t.id=? AND t.branch_id=? FOR UPDATE OF r
""",
                    Long.class,
                    trip,
                    branch);
            var states =
                    jdbc.queryForList(
                            "SELECT state FROM delivery_trips WHERE id=? AND branch_id=? FOR"
                                    + " UPDATE",
                            String.class,
                            trip,
                            branch);
            if (riderBearer != null) {
                var rider = devices.workspace(riderBearer);
                if (rider.branchId() != branch
                        || !Boolean.TRUE.equals(
                                jdbc.queryForObject(
                                        "SELECT EXISTS(SELECT 1 FROM delivery_trips WHERE id=? AND"
                                                + " rider_id=? AND branch_id=?)",
                                        Boolean.class,
                                        trip,
                                        rider.riderId(),
                                        branch)))
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            if (states.isEmpty()
                    || !List.of("ACCEPTED", "IN_PROGRESS", "COMPLETED").contains(states.getFirst()))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Trip was replaced or released. Refresh the desk.");
            if ("COMPLETED".equals(states.getFirst()) || "IN_PROGRESS".equals(states.getFirst())) {
                if (Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                """
SELECT EXISTS(SELECT 1 FROM delivery_trip_stops s JOIN orders o ON o.id=s.order_id
WHERE s.trip_id=? AND o.order_status NOT IN ('OUT_FOR_DELIVERY','DELIVERED'))
""",
                                Boolean.class,
                                trip)))
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT, "Trip needs supervisor recovery.");
                return List.of();
            }
            var stops =
                    jdbc.query(
                            """
SELECT o.id,o.order_number,o.order_status,s.sequence,extract(epoch FROM s.eta)::bigint
FROM delivery_trip_stops s JOIN orders o ON o.id=s.order_id WHERE s.trip_id=? AND s.active AND o.branch_id=? ORDER BY o.id
""",
                            (rs, row) ->
                                    new StopView(
                                            rs.getLong(1),
                                            rs.getString(2),
                                            rs.getString(3),
                                            rs.getInt(4),
                                            rs.getLong(5),
                                            ""),
                            trip,
                            branch);
            if (stops.size() != ids.size()
                    || stops.stream().anyMatch(s -> !"READY_FOR_DELIVERY".equals(s.state())))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "All trip stops must be ready.");
            if (riderBearer != null) {
                pickupCodes.consume(trip, manifest.code(), true);
            } else if (manifest != null) {
                var expected =
                        stops.stream()
                                .map(StopView::orderNumber)
                                .collect(java.util.stream.Collectors.toSet());
                if (manifest.orderNumbers() == null
                        || manifest.orderNumbers().size() != stops.size()
                        || !expected.equals(new HashSet<>(manifest.orderNumbers()))) {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "Check the labels on every package for this rider.");
                }
                if (!issuing) pickupCodes.consume(trip, manifest.code());
            }
            if (!issuing) cancelPendingRevision(trip);
            return stops;
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryTrips.class,
                    "lockHandover(long,UUID,PickupManifest,boolean,String)");
        }
    }

    /** Reads trip details for the selected branch, without exposing other branches. */
    public List<TripView> board(long branch) {
        final long started = MethodTiming.start(DeliveryTrips.class, "board(long)");
        try {
            authorize(branch, false);
            return views(branch, null, Instant.now());
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "board(long)");
        }
    }

    /** Reads only trips of the authenticated rider. */
    public List<TripView> riderTrips(String bearer) {
        final long started = MethodTiming.start(DeliveryTrips.class, "riderTrips(String)");
        try {
            requireEnabled();
            var rider = devices.workspace(bearer);
            return views(rider.branchId(), rider.riderId(), Instant.now());
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "riderTrips(String)");
        }
    }

    /** One database snapshot and one reference clock for every part of the rider response. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DeliveryTripController.RiderTrips riderSnapshot(String bearer) {
        final long started = MethodTiming.start(DeliveryTrips.class, "riderSnapshot(String)");
        try {
            requireEnabled();
            var rider = devices.workspace(bearer);
            Instant asOf =
                    jdbc.queryForObject("SELECT clock_timestamp()", java.sql.Timestamp.class)
                            .toInstant();
            return new DeliveryTripController.RiderTrips(
                    views(rider.branchId(), rider.riderId(), asOf),
                    asOf.toEpochMilli(),
                    resolvedOffers(rider.branchId(), rider.riderId(), asOf));
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "riderSnapshot(String)");
        }
    }

    /**
     * Returns only the authenticated rider's resolved offer alerts, independently of trip
     * pagination.
     */
    public List<UUID> resolvedOfferNotificationIds(String bearer) {
        final long started =
                MethodTiming.start(DeliveryTrips.class, "resolvedOfferNotificationIds(String)");
        try {
            requireEnabled();
            var rider = devices.workspace(bearer);
            return resolvedOffers(rider.branchId(), rider.riderId(), Instant.now());
        } finally {
            MethodTiming.finish(
                    started, DeliveryTrips.class, "resolvedOfferNotificationIds(String)");
        }
    }

    /** Reads resolved alerts scoped to the same rider and reference clock. */
    private List<UUID> resolvedOffers(long branch, long rider, Instant asOf) {
        final long started =
                MethodTiming.start(DeliveryTrips.class, "resolvedOffers(long,long,Instant)");
        try {
            return jdbc.queryForList(
                    """
SELECT t.id FROM delivery_trips t JOIN rider_offer_push_outbox n ON n.trip_id=t.id
WHERE t.rider_id=? AND t.branch_id=? AND (t.state<>'OFFERED' OR t.offer_expires_at<=?)
ORDER BY t.offer_expires_at DESC,t.id LIMIT 1000
""",
                    UUID.class,
                    rider,
                    branch,
                    java.sql.Timestamp.from(asOf));
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "resolvedOffers(long,long,Instant)");
        }
    }

    /** Loads active trip summaries and per-stop destinations within the verified scope. */
    private List<TripView> views(long branch, Long rider, Instant asOf) {
        final long started = MethodTiming.start(DeliveryTrips.class, "views(long,Long,Instant)");
        try {
            return jdbc.query(
                    """
SELECT t.id,t.rider_id,r.display_name,t.state,extract(epoch FROM t.depart_at)::bigint,extract(epoch FROM t.return_at)::bigint,
t.distance_metres,t.estimated_cost,t.estimated_payout,extract(epoch FROM t.offer_expires_at)::bigint,t.revision_of,
coalesce(t.forecast_road_based AND t.forecast_at>?::timestamptz-interval '2 minutes'
    AND d.location_at>?::timestamptz-interval '2 minutes' AND d.shift='ACTIVE'
    AND NOT d.revoked AND d.expires_at>?,false)
FROM delivery_trips t JOIN delivery_pilot_riders r ON r.id=t.rider_id
LEFT JOIN rider_devices d ON d.rider_id=t.rider_id
WHERE t.branch_id=? AND (?::bigint IS NULL OR t.rider_id=?) AND t.state IN ('OFFERED','ACCEPTED','IN_PROGRESS')
AND (t.state<>'OFFERED' OR t.offer_expires_at>?)
ORDER BY CASE WHEN ?::bigint IS NULL THEN 0 WHEN t.state='IN_PROGRESS' THEN 0
              WHEN t.state='ACCEPTED' THEN 1 ELSE 2 END,t.depart_at,t.id LIMIT 50
""",
                    (rs, row) ->
                            new TripView(
                                    rs.getObject(1, UUID.class),
                                    rs.getLong(2),
                                    rs.getString(3),
                                    rs.getString(4),
                                    rs.getLong(5),
                                    rs.getLong(6),
                                    rs.getLong(7),
                                    rs.getDouble(8),
                                    rs.getDouble(9),
                                    rs.getLong(10),
                                    jdbc.query(
                                            """
SELECT o.id,o.order_number,o.order_status,s.sequence,extract(epoch FROM s.eta)::bigint,
CASE WHEN ?::bigint IS NULL OR t.state IN ('ACCEPTED','IN_PROGRESS') THEN o.delivery_address_line ELSE o.delivery_locality END,
CASE WHEN next_stop.allowed OR (t.rider_id=? AND t.state='ACCEPTED' AND s.active
    AND o.order_status IN ('CONFIRMED','PREPARING','READY_FOR_DELIVERY')
    AND EXISTS (SELECT 1 FROM delivery_pilot_assignments a WHERE a.order_id=o.id
        AND a.trip_id=t.id AND a.rider_id=t.rider_id AND a.state='ASSIGNED'))
    THEN o.customer_phone END,
CASE WHEN next_stop.allowed THEN p.latitude END,
CASE WHEN next_stop.allowed THEN p.longitude END, o.delivery_preferred_arrival
FROM delivery_trip_stops s JOIN orders o ON o.id=s.order_id JOIN delivery_trips t ON t.id=s.trip_id
LEFT JOIN delivery_order_points p ON p.order_id=o.id
CROSS JOIN LATERAL (
    SELECT t.rider_id=? AND t.state='IN_PROGRESS' AND o.order_status='OUT_FOR_DELIVERY'
     AND NOT EXISTS(SELECT 1 FROM delivery_trip_stops earlier JOIN orders open_order ON open_order.id=earlier.order_id
                    WHERE earlier.trip_id=t.id AND earlier.sequence<s.sequence
                    AND open_order.order_status='OUT_FOR_DELIVERY') AS allowed
) next_stop
WHERE s.trip_id=? AND o.branch_id=? ORDER BY s.sequence
""",
                                            (stop, i) ->
                                                    new StopView(
                                                            stop.getLong(1),
                                                            stop.getString(2),
                                                            stop.getString(3),
                                                            stop.getInt(4),
                                                            stop.getLong(5),
                                                            stop.getString(6),
                                                            stop.getString(7),
                                                            stop.getObject(8, Double.class),
                                                            stop.getObject(9, Double.class),
                                                            stop.getObject(10, LocalTime.class)),
                                            rider,
                                            rider,
                                            rider,
                                            rs.getObject(1, UUID.class),
                                            branch),
                                    rs.getObject(11, UUID.class),
                                    rs.getBoolean(12)),
                    java.sql.Timestamp.from(asOf),
                    java.sql.Timestamp.from(asOf),
                    java.sql.Timestamp.from(asOf),
                    branch,
                    rider,
                    rider,
                    java.sql.Timestamp.from(asOf),
                    rider);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "views(long,Long,Instant)");
        }
    }

    /** Reads a fresh scoped location. Busy riders are routed from their predicted branch return. */
    private PickupPosition pickupPosition(long branch, long rider) {
        final long started = MethodTiming.start(DeliveryTrips.class, "pickupPosition(long,long)");
        try {
            return jdbc
                    .query(
                            """
SELECT b.latitude,b.longitude,d.latitude,d.longitude,
 EXISTS(SELECT 1 FROM delivery_trips t WHERE t.rider_id=r.id AND t.state='IN_PROGRESS')
FROM delivery_pilot_riders r JOIN branches b ON b.id=r.branch_id JOIN rider_devices d ON d.rider_id=r.id
WHERE r.id=? AND r.branch_id=? AND r.active AND b.active AND NOT d.revoked AND d.shift='ACTIVE'
 AND d.expires_at>clock_timestamp() AND d.last_seen>clock_timestamp()-interval '2 minutes'
 AND d.location_at>clock_timestamp()-interval '2 minutes' AND d.location_accuracy IS NOT NULL
 AND b.latitude IS NOT NULL AND b.longitude IS NOT NULL AND d.latitude IS NOT NULL AND d.longitude IS NOT NULL
""",
                            (rs, row) -> {
                                var origin =
                                        new DispatchTravelMatrix.Point(
                                                rs.getDouble(1), rs.getDouble(2));
                                boolean returning = rs.getBoolean(5);
                                return new PickupPosition(
                                        origin,
                                        returning
                                                ? origin
                                                : new DispatchTravelMatrix.Point(
                                                        rs.getDouble(3), rs.getDouble(4)),
                                        returning);
                            },
                            rider,
                            branch)
                    .stream()
                    .findFirst()
                    .orElse(null);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "pickupPosition(long,long)");
        }
    }

    /** Obtains a scoped pickup route without holding transactional order/rider locks. */
    private PickupForecast pickupForecast(long branch, UUID trip) {
        final long started = MethodTiming.start(DeliveryTrips.class, "pickupForecast(long,UUID)");
        try {
            var riders =
                    jdbc.queryForList(
                            "SELECT rider_id FROM delivery_trips WHERE id=? AND branch_id=? AND"
                                    + " state IN ('OFFERED','ACCEPTED')",
                            Long.class,
                            trip,
                            branch);
            if (riders.isEmpty()) return null;
            var position = pickupPosition(branch, riders.getFirst());
            if (position == null) return null;
            if (position.returning() || position.origin().equals(position.position()))
                return new PickupForecast(position, 0, 0);
            var matrix = routing.compute(List.of(position.origin(), position.position()), branch);
            if (!matrix.canOffer()) return null;
            return new PickupForecast(
                    position, matrix.matrix().seconds()[1][0], matrix.matrix().metres()[1][0]);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "pickupForecast(long,UUID)");
        }
    }

    /** Rechecks the translated schedule against every stop before extending a pickup prediction. */
    private boolean revalidatePickupTiming(UUID trip, PickupForecast forecast) {
        final long started =
                MethodTiming.start(
                        DeliveryTrips.class, "revalidatePickupTiming(UUID,PickupForecast)");
        try {
            if (forecast.position().returning()) return true;
            if (forecast.seconds() < 0 || forecast.metres() < 0) return false;
            // A rider at the branch can collect now; the original loading budget already applies.
            if (forecast.metres() == 0) return true;
            long depart =
                    jdbc.queryForObject(
                            "SELECT ceil(extract(epoch FROM depart_at))::bigint FROM delivery_trips"
                                    + " WHERE id=?",
                            Long.class,
                            trip);
            long delay =
                    Math.max(
                            0,
                            Instant.now().getEpochSecond()
                                    + forecast.seconds()
                                    + TripOptimizer.PICKUP_BUFFER_SECONDS
                                    - depart);
            if (delay == 0) return true;
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT EXISTS(SELECT 1 FROM delivery_trip_stops s JOIN delivery_trips t ON t.id=s.trip_id
 JOIN orders o ON o.id=s.order_id JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id
 WHERE t.id=? AND (s.active OR t.pending_revision) AND (
 s.eta+make_interval(secs=>?)>((w.service_date+COALESCE(o.delivery_promise_end,w.ends_at)) AT TIME ZONE 'Asia/Kolkata')
 OR (o.order_status='READY_FOR_DELIVERY' AND (COALESCE(o.delivery_ready_at,o.updated_at) AT TIME ZONE 'Asia/Kolkata')+make_interval(secs=>?)<t.depart_at+make_interval(secs=>?))
 OR (o.order_status<>'READY_FOR_DELIVERY' AND COALESCE(o.estimated_ready_at,o.delivery_planned_ready_at) IS NOT NULL
 AND ((COALESCE(o.estimated_ready_at,o.delivery_planned_ready_at) AT TIME ZONE 'Asia/Kolkata')+make_interval(secs=>?)<t.depart_at+make_interval(secs=>?)))))
""",
                            Boolean.class,
                            trip,
                            (double) delay,
                            (double) (Math.max(2, Math.min(60, holdMinutes)) * 60L),
                            (double) delay,
                            (double) (Math.max(2, Math.min(60, holdMinutes)) * 60L),
                            (double) delay))) return false;
            jdbc.update(
                    "UPDATE delivery_trips SET"
                        + " depart_at=depart_at+make_interval(secs=>?),return_at=return_at+make_interval(secs=>?),updated_at=clock_timestamp()"
                        + " WHERE id=?",
                    (double) delay,
                    (double) delay,
                    trip);
            jdbc.update(
                    "UPDATE delivery_trip_stops SET eta=eta+make_interval(secs=>?) WHERE trip_id=?",
                    (double) delay,
                    trip);
            return true;
        } finally {
            MethodTiming.finish(
                    started, DeliveryTrips.class, "revalidatePickupTiming(UUID,PickupForecast)");
        }
    }

    /** Accepts or declines an offer atomically for the authenticated rider. */
    public void decide(String bearer, UUID trip, boolean accept) {
        final long started = MethodTiming.start(DeliveryTrips.class, "decide(String,UUID,boolean)");
        try {
            requireEnabled();
            var rider = devices.workspace(bearer);
            var scoped =
                    jdbc.queryForList(
                            "SELECT id FROM delivery_trips WHERE id=? AND rider_id=? AND"
                                    + " branch_id=? AND state='OFFERED'",
                            UUID.class,
                            trip,
                            rider.riderId(),
                            rider.branchId());
            var forecast =
                    accept && !scoped.isEmpty() ? pickupForecast(rider.branchId(), trip) : null;
            transactions.executeWithoutResult(
                    status -> decideLocked(bearer, trip, accept, forecast));
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "decide(String,UUID,boolean)");
        }
    }

    /** Revalidates the pickup forecast and applies rider consent in a single transaction. */
    private void decideLocked(String bearer, UUID trip, boolean accept, PickupForecast forecast) {
        final long started =
                MethodTiming.start(
                        DeliveryTrips.class, "decideLocked(String,UUID,boolean,PickupForecast)");
        try {
            var rider = devices.workspace(bearer);
            var orders =
                    jdbc.queryForList(
                            """
SELECT s.order_id FROM delivery_trip_stops s JOIN delivery_trips t ON t.id=s.trip_id
WHERE t.id=? AND t.rider_id=? AND t.branch_id=? ORDER BY s.order_id
""",
                            Long.class,
                            trip,
                            rider.riderId(),
                            rider.branchId());
            if (orders.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            for (long id : orders)
                jdbc.queryForList("SELECT id FROM orders WHERE id=? FOR UPDATE", Long.class, id);
            jdbc.queryForList(
                    "SELECT id FROM delivery_pilot_riders WHERE id=? FOR UPDATE",
                    Long.class,
                    rider.riderId());
            rider = devices.workspace(bearer);
            var state =
                    jdbc.queryForList(
                            "SELECT state FROM delivery_trips WHERE id=? AND rider_id=? FOR UPDATE",
                            String.class,
                            trip,
                            rider.riderId());
            if (state.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            String target = accept ? "ACCEPTED" : "DECLINED";
            // A lost response can be retried after pickup, completion, revision or shift end.
            // The recorded decision applies only to this rider's trip and performs no writes.
            if (target.equals(state.getFirst())
                    || Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS(SELECT 1 FROM delivery_trip_events WHERE"
                                            + " trip_id=? AND kind=?)",
                                    Boolean.class,
                                    trip,
                                    target))) return;
            if (accept && !"ACTIVE".equals(rider.shift()))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Start an active shift first.");
            if (accept
                    && !Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    """
SELECT EXISTS(SELECT 1 FROM rider_devices WHERE rider_id=? AND NOT revoked AND location_at>clock_timestamp()-interval '2 minutes' AND location_accuracy IS NOT NULL)
""",
                                    Boolean.class,
                                    rider.riderId())))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Location is stale. Refresh your on-duty location before accepting.");

            // A previous trip can slip after the offer was reserved. Reject before retiring
            // any original revision or writing assignments. Refreshes share the rider lock.
            if (accept
                    && Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    """
SELECT EXISTS(SELECT 1 FROM delivery_trips t JOIN delivery_trips prev ON prev.rider_id=t.rider_id
 WHERE t.id=? AND prev.state='IN_PROGRESS'
 AND prev.return_at+make_interval(secs=>?)>t.depart_at)
""",
                                    Boolean.class,
                                    trip,
                                    (double) TripOptimizer.PICKUP_BUFFER_SECONDS)))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Previous trip return no longer permits the planned pickup.");

            if (accept
                    && "OFFERED".equals(state.getFirst())
                    && (forecast == null
                            || !Objects.equals(
                                    forecast.position(),
                                    pickupPosition(rider.branchId(), rider.riderId()))
                            || !revalidatePickupTiming(trip, forecast)))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Pickup travel changed or cannot meet the delivery window. Refresh the"
                                + " offer.");

            var originals =
                    jdbc.queryForList(
                            "SELECT revision_of FROM delivery_trips WHERE id=? AND"
                                    + " pending_revision",
                            UUID.class,
                            trip);
            if (accept && !originals.isEmpty()) {
                UUID original = originals.getFirst();
                if (!"OFFERED".equals(state.getFirst())
                        || jdbc.queryForList(
                                        """
SELECT id FROM delivery_trips WHERE id=? AND state='ACCEPTED' AND rider_id=? AND branch_id=? FOR UPDATE
""",
                                        UUID.class,
                                        original,
                                        rider.riderId(),
                                        rider.branchId())
                                .isEmpty())
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT, "Original trip already changed.");
                var originalIds =
                        jdbc.queryForList(
                                "SELECT order_id FROM delivery_trip_stops WHERE trip_id=? AND"
                                        + " active ORDER BY order_id",
                                Long.class,
                                original);
                if (originalIds.isEmpty() || !orders.containsAll(originalIds))
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT, "Original itinerary changed.");
                // Old commitments are retired only inside the successful acceptance transaction.
                jdbc.update(
                        "UPDATE delivery_trips SET state='CANCELLED',updated_at=clock_timestamp()"
                                + " WHERE id=?",
                        original);
                jdbc.update(
                        "UPDATE delivery_trip_stops SET active=false WHERE trip_id=?", original);
                jdbc.update(
                        "UPDATE delivery_pilot_assignments SET"
                                + " state='EXCEPTION',outcome='TRIP_REVISED' WHERE trip_id=? AND"
                                + " state='ASSIGNED'",
                        original);
                jdbc.update("UPDATE delivery_trip_stops SET active=true WHERE trip_id=?", trip);
                jdbc.update(
                        "INSERT INTO delivery_trip_events(trip_id,kind,detail) VALUES"
                                + " (?,'REVISED','Rider accepted replacement itinerary')",
                        original);
            }
            if (jdbc.update(
                            """
UPDATE delivery_trips SET state=?,pending_revision=false,updated_at=clock_timestamp()
WHERE id=? AND state='OFFERED' AND offer_expires_at>clock_timestamp()
""",
                            target,
                            trip)
                    != 1)
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Offer is no longer available.");
            jdbc.update(
                    "INSERT INTO delivery_trip_events(trip_id,kind,detail) VALUES (?,?,?)",
                    trip,
                    target,
                    "Rider " + rider.riderId());
            if (!accept) {
                jdbc.update("UPDATE delivery_trip_stops SET active=false WHERE trip_id=?", trip);
                return;
            }
            for (long id : orders) {
                int changed =
                        jdbc.update(
                                """
INSERT INTO delivery_pilot_assignments(order_id,rider_id,window_id,state,trip_id)
SELECT o.id,?,o.delivery_window_id,'ASSIGNED',? FROM orders o JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id
JOIN delivery_zones z ON z.id=w.zone_id JOIN delivery_rider_availability v ON v.window_id=w.id AND v.rider_id=? AND v.available
JOIN delivery_trip_stops s ON s.order_id=o.id AND s.trip_id=? AND s.active
JOIN delivery_trips t ON t.id=s.trip_id
WHERE o.id=? AND o.branch_id=? AND o.order_status IN ('CONFIRMED','PREPARING','READY_FOR_DELIVERY')
  AND z.active AND NOT z.rider_paused AND NOT w.paused
  AND (w.service_date+COALESCE(o.delivery_promise_end,w.ends_at)) AT TIME ZONE 'Asia/Kolkata'>=s.eta+GREATEST(interval '0 seconds',clock_timestamp()-t.depart_at)
  AND (w.service_date+COALESCE(o.delivery_promise_start,w.starts_at)) AT TIME ZONE 'Asia/Kolkata'<=s.eta
  AND (o.order_status<>'READY_FOR_DELIVERY' OR (COALESCE(o.delivery_ready_at,o.updated_at) AT TIME ZONE 'Asia/Kolkata')+make_interval(secs=>?)>=GREATEST(t.depart_at,clock_timestamp()))
  AND (o.order_status='READY_FOR_DELIVERY' OR (clock_timestamp()<=t.depart_at+interval '3 minutes'
       AND (COALESCE(o.estimated_ready_at,o.delivery_planned_ready_at) IS NULL OR COALESCE(o.estimated_ready_at,o.delivery_planned_ready_at) AT TIME ZONE 'Asia/Kolkata'<=t.depart_at)))
  AND NOT EXISTS(SELECT 1 FROM delivery_trips prev WHERE prev.rider_id=t.rider_id AND prev.state='IN_PROGRESS' AND prev.return_at+make_interval(secs=>?)>t.depart_at)
  AND NOT EXISTS(SELECT 1 FROM paid_order_acceptance pa WHERE pa.order_id=o.id AND pa.state<>'ACCEPTED')
  AND NOT EXISTS(SELECT 1 FROM delivery_partner_fallback f WHERE f.order_id=o.id AND f.state IN ('UNCERTAIN','CONFIRMED','COLLECTED'))
ON CONFLICT(order_id) DO UPDATE SET rider_id=excluded.rider_id,window_id=excluded.window_id,state='ASSIGNED',trip_id=excluded.trip_id,outcome=NULL,updated_at=CURRENT_TIMESTAMP
WHERE delivery_pilot_assignments.state='EXCEPTION'
""",
                                rider.riderId(),
                                trip,
                                rider.riderId(),
                                trip,
                                id,
                                rider.branchId(),
                                (double) (Math.max(2, Math.min(60, holdMinutes)) * 60L),
                                (double) TripOptimizer.PICKUP_BUFFER_SECONDS);
                if (changed != 1)
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT, "Order changed; refresh trip.");
            }
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryTrips.class,
                    "decideLocked(String,UUID,boolean,PickupForecast)");
        }
    }

    /** Expires offers and releases their order reservations using only a locked trip row. */
    @Transactional
    public void expire() {
        final long started = MethodTiming.start(DeliveryTrips.class, "expire()");
        try {
            if (!available()) return;
            jdbc.update(
                    """
WITH expired AS (UPDATE delivery_trips SET state='EXPIRED',updated_at=clock_timestamp()
  WHERE state='OFFERED' AND offer_expires_at<=clock_timestamp() RETURNING id)
UPDATE delivery_trip_stops SET active=false WHERE trip_id IN (SELECT id FROM expired)
""");
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "expire()");
        }
    }

    /** Cancels uncollected offers and accepted trips using the same order and rider locks. */
    @Transactional
    public void cancel(long branch, UUID trip) {
        final long started = MethodTiming.start(DeliveryTrips.class, "cancel(long,UUID)");
        try {
            authorize(branch, true);
            release(branch, trip, true);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "cancel(long,UUID)");
        }
    }

    /** Releases an uncollected trip when the rider or order eligibility disappears. */
    public void release(long branch, UUID trip, boolean forced) {
        final long started = MethodTiming.start(DeliveryTrips.class, "release(long,UUID,boolean)");
        try {
            var forecast = forced ? null : pickupForecast(branch, trip);
            transactions.executeWithoutResult(status -> release(branch, trip, forced, forecast));
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "release(long,UUID,boolean)");
        }
    }

    /** Releases uncollected stops under ordered locks; automated revisions have no staff actor. */
    private void release(long branch, UUID trip, boolean forced, PickupForecast forecast) {
        final long started =
                MethodTiming.start(
                        DeliveryTrips.class, "release(long,UUID,boolean,PickupForecast)");
        try {
            var orderIds =
                    jdbc.queryForList(
                            """
SELECT s.order_id FROM delivery_trip_stops s JOIN delivery_trips t ON t.id=s.trip_id
WHERE t.id=? AND t.branch_id=? ORDER BY s.order_id
""",
                            Long.class,
                            trip,
                            branch);
            if (orderIds.isEmpty()) return;
            for (long id : orderIds)
                jdbc.queryForList("SELECT id FROM orders WHERE id=? FOR UPDATE", Long.class, id);
            var riderIds =
                    jdbc.queryForList(
                            "SELECT rider_id FROM delivery_trips WHERE id=? AND branch_id=?",
                            Long.class,
                            trip,
                            branch);
            if (riderIds.isEmpty()) return;
            jdbc.queryForList(
                    "SELECT id FROM delivery_pilot_riders WHERE id=? FOR UPDATE",
                    Long.class,
                    riderIds.getFirst());
            var current =
                    jdbc.queryForList(
                            "SELECT state FROM delivery_trips WHERE id=? AND branch_id=? FOR"
                                    + " UPDATE",
                            String.class,
                            trip,
                            branch);
            if (current.isEmpty() || !List.of("OFFERED", "ACCEPTED").contains(current.getFirst())) {
                if (forced)
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT, "Trip already collected or closed.");
                return;
            }
            boolean invalid =
                    Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    """
SELECT EXISTS(SELECT 1 FROM delivery_trips t LEFT JOIN rider_devices d ON d.rider_id=t.rider_id
   JOIN delivery_pilot_riders r ON r.id=t.rider_id WHERE t.id=? AND
   ( (t.pending_revision AND NOT EXISTS(SELECT 1 FROM delivery_trips orig WHERE orig.id=t.revision_of AND orig.state='ACCEPTED')) OR NOT r.active OR d.rider_id IS NULL OR d.revoked OR d.expires_at<=clock_timestamp()
     OR ((t.state='OFFERED' OR d.shift<>'PAUSED') AND
         (d.shift<>'ACTIVE' OR d.last_seen<=clock_timestamp()-interval '2 minutes'
          OR d.location_at IS NULL OR d.location_at<=clock_timestamp()-interval '2 minutes'))
     OR EXISTS(SELECT 1 FROM delivery_trips prev WHERE prev.rider_id=t.rider_id AND prev.state='IN_PROGRESS'
        AND prev.return_at+make_interval(secs=>?)>t.depart_at)
     OR EXISTS(SELECT 1 FROM delivery_trip_stops s JOIN orders o ON o.id=s.order_id
           WHERE s.trip_id=t.id AND s.active AND (o.order_status NOT IN ('CONFIRMED','PREPARING','READY_FOR_DELIVERY')
             OR o.branch_id<>t.branch_id
             OR NOT EXISTS(SELECT 1 FROM delivery_capacity_windows w JOIN delivery_zones z ON z.id=w.zone_id
                  JOIN delivery_rider_availability v ON v.window_id=w.id AND v.rider_id=t.rider_id AND v.available
                  WHERE w.id=o.delivery_window_id AND NOT w.paused AND z.active AND NOT z.rider_paused)
             OR (t.state='ACCEPTED' AND NOT EXISTS(SELECT 1 FROM delivery_pilot_assignments a WHERE a.order_id=o.id AND a.trip_id=t.id AND a.rider_id=t.rider_id AND a.state='ASSIGNED'))))))
""",
                                    Boolean.class,
                                    trip,
                                    (double) TripOptimizer.PICKUP_BUFFER_SECONDS));
            if (!forced && !invalid)
                invalid =
                        Boolean.TRUE.equals(
                                jdbc.queryForObject(
                                        """
SELECT EXISTS(SELECT 1 FROM delivery_trip_stops s JOIN delivery_trips t ON t.id=s.trip_id
  JOIN orders o ON o.id=s.order_id JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id
  WHERE t.id=? AND s.active AND ((o.order_status<>'READY_FOR_DELIVERY' AND
     (clock_timestamp()>t.depart_at+interval '3 minutes' OR
       (COALESCE(o.estimated_ready_at,o.delivery_planned_ready_at) IS NOT NULL AND COALESCE(o.estimated_ready_at,o.delivery_planned_ready_at) AT TIME ZONE 'Asia/Kolkata'>t.depart_at)))
   OR (o.order_status='READY_FOR_DELIVERY' AND (COALESCE(o.delivery_ready_at,o.updated_at) AT TIME ZONE 'Asia/Kolkata')+make_interval(secs=>?)<
       GREATEST(clock_timestamp(),t.depart_at,COALESCE((SELECT max(p.return_at)+make_interval(secs=>?) FROM delivery_trips p WHERE p.rider_id=t.rider_id AND p.state='IN_PROGRESS'),t.depart_at)))
   OR s.eta+GREATEST(interval '0 seconds',clock_timestamp()-t.depart_at,
       COALESCE((SELECT max(p.return_at)+make_interval(secs=>?)-t.depart_at FROM delivery_trips p WHERE p.rider_id=t.rider_id AND p.state='IN_PROGRESS'),interval '0 seconds'))>
    ((w.service_date+COALESCE(o.delivery_promise_end,w.ends_at)) AT TIME ZONE 'Asia/Kolkata')))
""",
                                        Boolean.class,
                                        trip,
                                        (double) (Math.max(2, Math.min(60, holdMinutes)) * 60L),
                                        (double) TripOptimizer.PICKUP_BUFFER_SECONDS,
                                        (double) TripOptimizer.PICKUP_BUFFER_SECONDS));
            if (!forced
                    && !invalid
                    && forecast != null
                    && Objects.equals(
                            forecast.position(), pickupPosition(branch, riderIds.getFirst())))
                invalid = !revalidatePickupTiming(trip, forecast);
            if (!forced && !invalid) return;
            cancelPendingRevision(trip);
            jdbc.update(
                    "UPDATE delivery_trips SET state='CANCELLED',updated_at=clock_timestamp() WHERE"
                            + " id=?",
                    trip);
            jdbc.update(
                    "INSERT INTO delivery_trip_events(trip_id,kind,detail) VALUES"
                            + " (?,'CANCELLED',?)",
                    trip,
                    forced
                            ? "Staff "
                                    + staff.getCurrentStaff().getId()
                                    + " released before collection"
                            : "Rider or order eligibility changed");
            jdbc.update("UPDATE delivery_trip_stops SET active=false WHERE trip_id=?", trip);
            jdbc.update(
                    "UPDATE delivery_pilot_assignments SET"
                        + " state='EXCEPTION',outcome='TRIP_RELEASED',updated_at=CURRENT_TIMESTAMP"
                        + " WHERE trip_id=? AND state='ASSIGNED'",
                    trip);
        } finally {
            MethodTiming.finish(
                    started, DeliveryTrips.class, "release(long,UUID,boolean,PickupForecast)");
        }
    }

    /**
     * Invalidates a pending amendment if its original is collected or released. Rider row is held.
     */
    private void cancelPendingRevision(UUID original) {
        final long started = MethodTiming.start(DeliveryTrips.class, "cancelPendingRevision(UUID)");
        try {
            jdbc.update(
                    """
WITH cancelled AS (UPDATE delivery_trips SET state='CANCELLED',updated_at=clock_timestamp()
WHERE revision_of=? AND pending_revision AND state='OFFERED' RETURNING id)
UPDATE delivery_trip_stops SET active=false WHERE trip_id IN(SELECT id FROM cancelled)
""",
                    original);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "cancelPendingRevision(UUID)");
        }
    }

    /**
     * Supervisor-confirmed custody transfer, with explicit compensation and ordered arrival
     * estimates.
     */
    public record Rescue(
            long replacementRiderId,
            boolean handoverConfirmed,
            String reason,
            java.math.BigDecimal originalCompensation,
            java.math.BigDecimal replacementCompensation,
            List<Integer> arrivalMinutes) {}

    /**
     * Transfers only physically handed-over, undelivered packages. No status or inventory is
     * falsely completed; original stop history is retained for audit and compensation.
     */
    @Transactional
    public UUID rescue(long branch, UUID original, Rescue request) {
        final long started = MethodTiming.start(DeliveryTrips.class, "rescue(long,UUID,Rescue)");
        try {
            authorize(branch, true);
            staff.requirePermission(PermissionName.BRANCH_MANAGE);
            if (request == null
                    || !request.handoverConfirmed()
                    || request.reason() == null
                    || request.reason().isBlank()
                    || request.reason().length() > 240
                    || !validCompensation(request.originalCompensation())
                    || !validCompensation(request.replacementCompensation())
                    || request.arrivalMinutes() == null)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "Confirm physical handover, reason, compensation and stop ETAs.");
            var ids =
                    jdbc.queryForList(
                            """
SELECT s.order_id FROM delivery_trip_stops s JOIN delivery_trips t ON t.id=s.trip_id
WHERE t.id=? AND t.branch_id=? ORDER BY s.order_id
""",
                            Long.class,
                            original,
                            branch);
            if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            for (long id : ids)
                jdbc.queryForList("SELECT id FROM orders WHERE id=? FOR UPDATE", Long.class, id);
            long originalRider =
                    jdbc.queryForObject(
                            "SELECT rider_id FROM delivery_trips WHERE id=? AND branch_id=?",
                            Long.class,
                            original,
                            branch);
            if (originalRider == request.replacementRiderId())
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose another rider.");
            for (long rider :
                    java.util.stream.LongStream.of(originalRider, request.replacementRiderId())
                            .sorted()
                            .toArray())
                jdbc.queryForList(
                        "SELECT id FROM delivery_pilot_riders WHERE id=? AND branch_id=? FOR"
                                + " UPDATE",
                        Long.class,
                        rider,
                        branch);
            var state =
                    jdbc.queryForObject(
                            "SELECT state FROM delivery_trips WHERE id=? AND branch_id=? FOR"
                                    + " UPDATE",
                            String.class,
                            original,
                            branch);
            if (!"IN_PROGRESS".equals(state))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Only an in-transit trip can be rescued.");
            if (!Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            """
SELECT EXISTS(SELECT 1 FROM delivery_pilot_riders r JOIN rider_devices d ON d.rider_id=r.id
WHERE r.id=? AND r.branch_id=? AND r.active AND NOT d.revoked AND d.shift='ACTIVE' AND d.expires_at>clock_timestamp()
AND d.last_seen>clock_timestamp()-interval '2 minutes')
AND NOT EXISTS(SELECT 1 FROM delivery_trips WHERE rider_id=? AND state IN ('OFFERED','ACCEPTED','IN_PROGRESS'))
AND NOT EXISTS(SELECT 1 FROM delivery_pilot_assignments WHERE rider_id=? AND state IN ('ASSIGNED','DISPATCHED'))
""",
                            Boolean.class,
                            request.replacementRiderId(),
                            branch,
                            request.replacementRiderId(),
                            request.replacementRiderId())))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Replacement rider is unavailable.");
            var remaining =
                    jdbc.queryForList(
                            """
SELECT s.order_id FROM delivery_trip_stops s JOIN orders o ON o.id=s.order_id
JOIN delivery_pilot_assignments a ON a.order_id=o.id AND a.trip_id=s.trip_id
WHERE s.trip_id=? AND s.active AND o.branch_id=? AND o.order_status='OUT_FOR_DELIVERY' AND a.state='DISPATCHED' ORDER BY s.sequence
""",
                            Long.class,
                            original,
                            branch);
            if (remaining.isEmpty()
                    || remaining.size() != request.arrivalMinutes().size()
                    || remaining.size()
                            != jdbc.queryForObject(
                                    "SELECT count(*) FROM delivery_trip_stops WHERE trip_id=? AND"
                                            + " active",
                                    Integer.class,
                                    original))
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Remaining stops changed; refresh the desk.");
            int prior = 0;
            for (Integer minutes : request.arrivalMinutes()) {
                if (minutes == null || minutes <= prior || minutes > 180)
                    throw new ResponseStatusException(
                            HttpStatus.BAD_REQUEST,
                            "Provide increasing arrival minutes (1–180) for each remaining stop.");
                prior = minutes;
            }
            // Capacity uses the same unit definition as ordinary dispatch.
            Integer units =
                    jdbc.queryForObject(
                            """
SELECT COALESCE(sum(GREATEST(i.quantity,COALESCE(ceil(i.weight_grams/500.0)::int,0))),0)::int
FROM order_items i JOIN delivery_trip_stops s ON s.order_id=i.order_id WHERE s.trip_id=? AND s.active
""",
                            Integer.class,
                            original);
            if (units > capacity)
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Replacement capacity exceeded.");
            UUID replacement = UUID.randomUUID();
            long now = Instant.now().getEpochSecond();
            jdbc.update(
                    """
INSERT INTO delivery_trips(id,branch_id,rider_id,state,offer_expires_at,depart_at,return_at,distance_metres,estimated_cost,estimated_payout)
VALUES (?,?,?,'IN_PROGRESS',clock_timestamp(),clock_timestamp(),to_timestamp(?),0,?,?)
""",
                    replacement,
                    branch,
                    request.replacementRiderId(),
                    now + (prior + 20) * 60L,
                    request.replacementCompensation(),
                    request.replacementCompensation());
            jdbc.update(
                    "UPDATE delivery_trip_stops SET active=false WHERE trip_id=? AND active",
                    original);
            int seq = 0;
            for (long id : remaining) {
                long eta = now + request.arrivalMinutes().get(seq) * 60L;
                if (!Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "SELECT"
                                    + " (w.service_date+COALESCE(o.delivery_promise_start,w.starts_at))"
                                    + " AT TIME ZONE 'Asia/Kolkata'<=to_timestamp(?) FROM orders o"
                                    + " JOIN delivery_capacity_windows w ON"
                                    + " w.id=o.delivery_window_id WHERE o.id=?",
                                Boolean.class,
                                eta,
                                id)))
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT, "A rescue ETA is before the promised window.");
                jdbc.update(
                        "INSERT INTO delivery_trip_stops(trip_id,order_id,sequence,eta) VALUES"
                                + " (?,?,?,to_timestamp(?))",
                        replacement,
                        id,
                        ++seq,
                        eta);
                if (jdbc.update(
                                "UPDATE delivery_pilot_assignments SET"
                                        + " trip_id=?,rider_id=?,updated_at=clock_timestamp() WHERE"
                                        + " order_id=? AND trip_id=? AND state='DISPATCHED'",
                                replacement,
                                request.replacementRiderId(),
                                id,
                                original)
                        != 1)
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Assignment changed.");
            }
            // A failed rider cannot receive new offers until explicitly returning to duty.
            jdbc.update(
                    "UPDATE rider_devices SET"
                        + " shift='PAUSED',shift_started_at=clock_timestamp(),latitude=NULL,longitude=NULL,location_at=NULL,location_accuracy=NULL"
                        + " WHERE rider_id=?",
                    originalRider);
            cancelPendingRevision(original);
            jdbc.update(
                    "UPDATE delivery_trips SET"
                        + " state='RESCUED',estimated_payout=?,updated_at=clock_timestamp() WHERE"
                        + " id=?",
                    request.originalCompensation(),
                    original);
            jdbc.update(
                    """
INSERT INTO delivery_trip_rescues(original_trip_id,replacement_trip_id,staff_id,original_compensation,replacement_compensation,reason)
VALUES (?,?,?,?,?,?)
""",
                    original,
                    replacement,
                    staff.getCurrentStaff().getId(),
                    request.originalCompensation(),
                    request.replacementCompensation(),
                    request.reason().trim());
            jdbc.update(
                    "INSERT INTO delivery_trip_events(trip_id,kind,detail) VALUES"
                            + " (?,'RESCUED','Supervisor confirmed physical custody"
                            + " transfer'),(?,'RESCUE','Replacement rider received remaining"
                            + " packages')",
                    original,
                    replacement);
            return replacement;
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "rescue(long,UUID,Rescue)");
        }
    }

    /** Bounds audited compensation to non-negative rupee values within the persisted precision. */
    private boolean validCompensation(BigDecimal value) {
        final long started =
                MethodTiming.start(DeliveryTrips.class, "validCompensation(BigDecimal)");
        try {
            return value != null
                    && value.signum() >= 0
                    && value.scale() <= 2
                    && value.compareTo(new java.math.BigDecimal("100000")) <= 0;
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "validCompensation(BigDecimal)");
        }
    }

    /** Returns trip IDs to revalidate without retaining locks during background scheduling. */
    public List<UUID> pending(long branch) {
        final long started = MethodTiming.start(DeliveryTrips.class, "pending(long)");
        try {
            return jdbc.queryForList(
                    "SELECT id FROM delivery_trips WHERE branch_id=? AND state IN"
                            + " ('OFFERED','ACCEPTED') ORDER BY offered_at LIMIT 100",
                    UUID.class,
                    branch);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "pending(long)");
        }
    }

    /** Returns a minimal branch-scoped pickup list to authenticated staff. */
    public List<TripView> staffBoard(long branch) {
        final long started = MethodTiming.start(DeliveryTrips.class, "staffBoard(long)");
        try {
            requireEnabled();
            return views(branch, null, Instant.now()).stream()
                    .map(
                            t ->
                                    new TripView(
                                            t.id(),
                                            t.riderId(),
                                            t.rider(),
                                            t.state(),
                                            t.departure(),
                                            t.returnAt(),
                                            t.metres(),
                                            t.cost(),
                                            t.payout(),
                                            t.expiresAt(),
                                            t.stops().stream()
                                                    .map(
                                                            s ->
                                                                    new StopView(
                                                                            s.orderId(),
                                                                            s.orderNumber(),
                                                                            s.state(),
                                                                            s.sequence(),
                                                                            s.eta(),
                                                                            ""))
                                                    .toList(),
                                            t.revisionOf(),
                                            t.liveRoadForecast()))
                    .toList();
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "staffBoard(long)");
        }
    }

    /**
     * Refreshes remaining delivery ETAs and projected return using live positions; preserves the
     * accepted stop order.
     */
    public void refreshRunning(long branch) {
        final long started = MethodTiming.start(DeliveryTrips.class, "refreshRunning(long)");
        try {
            for (var trip : runningTrips(branch, null)) {
                var stops = runningStops(branch, trip.id());
                if (stops.isEmpty()) continue;
                List<DispatchTravelMatrix.Point> points = new ArrayList<>();
                points.add(trip.position());
                for (var stop : stops) points.add(stop.point());
                points.add(trip.origin());
                var matrix = routing.compute(points, branch);
                if (!matrix.canOffer()) continue;
                long eta = Instant.now().getEpochSecond();
                boolean usable = true;
                List<Long> times = new ArrayList<>();
                for (int i = 0; i < stops.size(); i++) {
                    long leg = matrix.matrix().seconds()[i][i + 1];
                    if (leg < 0) {
                        usable = false;
                        break;
                    }
                    eta = Math.max(stops.get(i).earliest(), eta + leg + 90);
                    times.add(eta);
                }
                long back = matrix.matrix().seconds()[stops.size()][stops.size() + 1];
                if (!usable || back < 0) continue;
                long returnAt = eta + back;
                transactions.executeWithoutResult(
                        status -> {
                            // Serialize return predictions with offer reservation/acceptance and
                            // release. Rider before trip, then stops, matches the lifecycle locks.
                            jdbc.queryForList(
                                    "SELECT r.id FROM delivery_pilot_riders r JOIN delivery_trips t"
                                            + " ON t.rider_id=r.id WHERE t.id=? FOR UPDATE OF r",
                                    Long.class,
                                    trip.id());
                            // A completion can lock the trip directly. Lock it before re-reading
                            // the snapshot, using the same rider -> trip -> stop ordering.
                            if (jdbc.queryForList(
                                            "SELECT id FROM delivery_trips WHERE id=? AND"
                                                + " branch_id=? AND state='IN_PROGRESS' FOR UPDATE",
                                            UUID.class,
                                            trip.id(),
                                            branch)
                                    .isEmpty()) return;
                            // Routing takes place outside locks. A newer GPS sample, another ETA
                            // refresh, stop completion, changed point/window or revoked device
                            // invalidates the entire result, including the projected return.
                            if (!runningTrips(branch, trip.id()).equals(List.of(trip))
                                    || !runningStops(branch, trip.id()).equals(stops)) return;
                            if (jdbc.update(
                                            "UPDATE delivery_trips SET"
                                                + " return_at=to_timestamp(?),updated_at=clock_timestamp(),"
                                                + " forecast_at=clock_timestamp(),forecast_road_based=?"
                                                + " WHERE id=? AND state='IN_PROGRESS'",
                                            returnAt,
                                            matrix.roadBased(),
                                            trip.id())
                                    == 0) return;
                            for (int i = 0; i < stops.size(); i++)
                                jdbc.update(
                                        "UPDATE delivery_trip_stops SET eta=to_timestamp(?) WHERE"
                                                + " trip_id=? AND order_id=? AND active",
                                        times.get(i),
                                        trip.id(),
                                        stops.get(i).id());
                        });
            }
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "refreshRunning(long)");
        }
    }

    /** Reads the exact GPS and trip revision used by a running-route calculation. */
    private List<RunningTrip> runningTrips(long branch, UUID trip) {
        final long started = MethodTiming.start(DeliveryTrips.class, "runningTrips(long,UUID)");
        try {
            return jdbc.query(
                    """
SELECT t.id,d.latitude,d.longitude,b.latitude,b.longitude,d.location_at,t.updated_at
FROM delivery_trips t JOIN rider_devices d ON d.rider_id=t.rider_id
JOIN branches b ON b.id=t.branch_id
WHERE t.branch_id=? AND (?::uuid IS NULL OR t.id=?::uuid) AND t.state='IN_PROGRESS'
AND d.location_at>clock_timestamp()-interval '2 minutes' AND d.location_accuracy IS NOT NULL
AND NOT d.revoked AND d.expires_at>clock_timestamp()
AND d.latitude IS NOT NULL AND d.longitude IS NOT NULL AND b.latitude IS NOT NULL AND b.longitude IS NOT NULL
""",
                    (rs, row) ->
                            new RunningTrip(
                                    rs.getObject(1, UUID.class),
                                    new DispatchTravelMatrix.Point(
                                            rs.getDouble(2), rs.getDouble(3)),
                                    new DispatchTravelMatrix.Point(
                                            rs.getDouble(4), rs.getDouble(5)),
                                    rs.getObject(6, OffsetDateTime.class),
                                    rs.getObject(7, OffsetDateTime.class)),
                    branch,
                    trip,
                    trip);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "runningTrips(long,UUID)");
        }
    }

    /** Reads ordered active destinations, including the window start used for each ETA. */
    private List<RunningStop> runningStops(long branch, UUID trip) {
        final long started = MethodTiming.start(DeliveryTrips.class, "runningStops(long,UUID)");
        try {
            return jdbc.query(
                    """
SELECT s.order_id,p.latitude,p.longitude,
extract(epoch FROM ((w.service_date+COALESCE(o.delivery_promise_start,w.starts_at)) AT TIME ZONE 'Asia/Kolkata'))::bigint
FROM delivery_trip_stops s JOIN delivery_order_points p ON p.order_id=s.order_id
JOIN orders o ON o.id=s.order_id JOIN delivery_capacity_windows w ON w.id=o.delivery_window_id
WHERE s.trip_id=? AND s.active AND o.branch_id=? AND o.order_status='OUT_FOR_DELIVERY'
ORDER BY s.sequence
""",
                    (rs, row) ->
                            new RunningStop(
                                    rs.getLong(1),
                                    new DispatchTravelMatrix.Point(
                                            rs.getDouble(2), rs.getDouble(3)),
                                    rs.getLong(4)),
                    trip,
                    branch);
        } finally {
            MethodTiming.finish(started, DeliveryTrips.class, "runningStops(long,UUID)");
        }
    }
}
