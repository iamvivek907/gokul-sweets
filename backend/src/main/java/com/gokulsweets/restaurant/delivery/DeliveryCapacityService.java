package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.delivery.topology.ZoneLookupService;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.dto.CreateOrderItemRequest;
import com.gokulsweets.restaurant.payment.enums.PaymentProviderType;
import com.gokulsweets.restaurant.payment.provider.phonepe.PhonePeProperties;
import com.gokulsweets.restaurant.payment.routing.PaymentRoutingService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Date;
import java.sql.Time;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/** Coordinates delivery capacity operations. */
@Service
@RequiredArgsConstructor
@Slf4j
public class DeliveryCapacityService {

    /** Time allowed to reach the payment page after reserving a PhonePe delivery window. */
    private static final Duration PHONEPE_CHECKOUT_HANDOFF = Duration.ofMinutes(1);

    private static final int LOCATION_PROBE_LIMIT = 12;
    private static final long LOCATION_PROBE_NANOS = Duration.ofSeconds(2).toNanos();

    private final EnhancementProperties flags;

    private final DeliveryZoneService zones;

    private final JdbcTemplate jdbc;

    private final Clock inventoryClock;

    private final DeliveryStockCheck stock;

    private final DeliveryBoundaryService boundaries;

    private final PaymentRoutingService paymentRouting;
    private final PhonePeProperties phonePe;
    private final DeliveryEconomicsService economics;

    @org.springframework.beans.factory.annotation.Autowired private ZoneLookupService topology;

    /**
     * Returns whether the configured prerequisites for this feature are enabled.
     *
     * @return the value of {@code flags.isDeliveryCapacity() && zones.enabled()}
     */
    public boolean enabled() {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryCapacityService.class, "enabled()");
        try {
            return flags.isDeliveryCapacity() && zones.enabled();
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, DeliveryCapacityService.class, "enabled()");
        }
    }

    /**
     * Configures delivery capacity data and returns the {@code Window} result.
     *
     * <p>Reads {@code delivery_zones}.
     *
     * <p>Writes {@code delivery_capacity_windows}.
     *
     * @param branchId the branch id supplied to this method
     * @param zoneId the zone id supplied to this method
     * @param input the input supplied to this method
     * @return the {@code Window} result
     * @throws IllegalArgumentException when the method rejects the request with {@code Capacity
     *     cannot be lower than existing reservations.}; {@code Rider capacity must be between 1 and
     *     1000.}; {@code Select a date within the next 30 IST business days.}; {@code Window must
     *     fit inside zone operating hours.}
     */
    @Transactional
    public Window configure(long branchId, long zoneId, WindowConfiguration input) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryCapacityService.class, "configure(long,long,WindowConfiguration)");
        try {
            requireEnabled();
            if (input.riderCapacity() < 1 || input.riderCapacity() > 1000)
                throw new IllegalArgumentException("Rider capacity must be between 1 and 1000.");
            LocalDate today = LocalDate.now(inventoryClock);
            if (input.serviceDate().isBefore(today)
                    || input.serviceDate().isAfter(today.plusDays(30)))
                throw new IllegalArgumentException(
                        "Select a date within the next 30 IST business days.");
            var zone =
                    jdbc
                            .query(
                                    """
SELECT CASE WHEN b.opening_time IS NOT NULL AND b.closing_time IS NOT NULL
            THEN greatest(z.opens_at,b.opening_time) END,
       CASE WHEN b.opening_time IS NOT NULL AND b.closing_time IS NOT NULL
            THEN least(z.closes_at,b.closing_time) END
FROM delivery_zones z JOIN branches b ON b.id=z.branch_id
WHERE z.id=? AND z.branch_id=? AND z.archived_at IS NULL FOR UPDATE OF z
""",
                                    (rs, row) ->
                                            new LocalTime[] {
                                                rs.getObject(1, LocalTime.class),
                                                rs.getObject(2, LocalTime.class)
                                            },
                                    zoneId,
                                    branchId)
                            .stream()
                            .findFirst()
                            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            if (!input.paused() && (zone[0] == null || zone[1] == null))
                throw new IllegalArgumentException(
                        "Set branch business hours before opening delivery windows.");
            if (!input.endsAt().isAfter(input.startsAt())
                    || (!input.paused()
                            && (input.startsAt().isBefore(zone[0])
                                    || input.endsAt().isAfter(zone[1]))))
                throw new IllegalArgumentException(
                        "Window must fit inside branch and zone operating hours.");
            var result =
                    jdbc.query(
                            """
INSERT INTO delivery_capacity_windows (zone_id, service_date, starts_at, ends_at, rider_capacity, paused)
VALUES (?, ?, ?, ?, ?, ?)
ON CONFLICT (zone_id, service_date, starts_at, ends_at) DO UPDATE SET
    rider_capacity = EXCLUDED.rider_capacity, paused = EXCLUDED.paused,
    recurring_managed = false, recurring_legacy = false, updated_at = CURRENT_TIMESTAMP
WHERE delivery_capacity_windows.reserved_count <= EXCLUDED.rider_capacity
RETURNING id, reserved_count
""",
                            (rs, row) ->
                                    new long[] {rs.getLong("id"), rs.getLong("reserved_count")},
                            zoneId,
                            Date.valueOf(input.serviceDate()),
                            Time.valueOf(input.startsAt()),
                            Time.valueOf(input.endsAt()),
                            input.riderCapacity(),
                            input.paused());
            if (result.isEmpty())
                throw new IllegalArgumentException(
                        "Capacity cannot be lower than existing reservations.");
            return new Window(
                    result.getFirst()[0],
                    zoneId,
                    input.serviceDate(),
                    input.startsAt(),
                    input.endsAt(),
                    input.riderCapacity(),
                    Math.toIntExact(result.getFirst()[1]),
                    input.paused());
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryCapacityService.class,
                    "configure(long,long,WindowConfiguration)");
        }
    }

    /**
     * Returns list information for delivery capacity.
     *
     * <p>Reads {@code delivery_capacity_windows}, {@code delivery_zones}.
     *
     * @param branchId the branch id supplied to this method
     * @param zoneId the zone id supplied to this method
     * @return the {@code List<Window>} result
     */
    @Transactional(readOnly = true)
    public List<Window> list(long branchId, long zoneId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryCapacityService.class, "list(long,long)");
        try {
            requireEnabled();
            return jdbc.query(
                    """
                    SELECT w.id, w.zone_id, w.service_date, w.starts_at, w.ends_at,
                           w.rider_capacity, w.reserved_count, w.paused
                    FROM delivery_capacity_windows w JOIN delivery_zones z ON z.id = w.zone_id
                    WHERE z.id = ? AND z.branch_id = ? AND w.service_date >= ?
                    ORDER BY w.service_date, w.starts_at
                    """,
                    (rs, row) ->
                            new Window(
                                    rs.getLong("id"),
                                    rs.getLong("zone_id"),
                                    rs.getDate("service_date").toLocalDate(),
                                    rs.getTime("starts_at").toLocalTime(),
                                    rs.getTime("ends_at").toLocalTime(),
                                    rs.getInt("rider_capacity"),
                                    rs.getInt("reserved_count"),
                                    rs.getBoolean("paused")),
                    zoneId,
                    branchId,
                    Date.valueOf(LocalDate.now(inventoryClock)));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, DeliveryCapacityService.class, "list(long,long)");
        }
    }

    /**
     * Returns quote information for delivery capacity.
     *
     * <p>Reads {@code branches}, {@code delivery_capacity_windows}, {@code delivery_pilot_riders},
     * {@code delivery_rider_availability}, {@code delivery_zones}.
     *
     * <p>Delegates to {@code DeliveryZoneService.canonical(...)}.
     *
     * @param request the request supplied to this method
     * @return the {@code Quote} result
     */
    @Transactional(readOnly = true)
    public Quote quote(QuoteRequest request) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryCapacityService.class, "quote(QuoteRequest)");
        try {
            return quote(request, null);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryCapacityService.class,
                    "quote(QuoteRequest)");
        }
    }

    /** Evaluates a network candidate already route-checked for exactly this cart and pin. */
    @Transactional(readOnly = true)
    Quote quote(QuoteRequest request, ZoneLookupService.Offer verifiedRoad) {
        long started =
                MethodTiming.start(
                        DeliveryCapacityService.class,
                        "quote(QuoteRequest,ZoneLookupService.Offer)");
        try {
            return quote(
                    request,
                    verifiedRoad == null
                            ? null
                            : new ZoneLookupService.Result("COVERED", List.of(verifiedRoad), null),
                    verifiedRoad != null);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryCapacityService.class,
                    "quote(QuoteRequest,ZoneLookupService.Offer)");
        }
    }

    /** Active and operational policy candidates shared by location and checkout. */
    private List<Long> availableZoneIds(
            long branchId,
            String postalCode,
            String localityKey,
            boolean pinned,
            boolean roadCovered) {
        long started =
                MethodTiming.start(
                        DeliveryCapacityService.class,
                        "availableZoneIds(long,String,String,boolean,boolean)");
        try {
            return jdbc.queryForList(
                    """
SELECT z.id FROM delivery_zones z JOIN branches b ON b.id = z.branch_id
WHERE z.branch_id = ? AND (z.postal_code = ? OR ?) AND (z.locality_key = ? OR ?)
  AND z.active AND NOT z.rider_paused AND b.active AND b.operational
  AND NOT EXISTS (SELECT 1 FROM branch_order_acceptance_settings a
      WHERE a.branch_id=b.id AND a.paused_at IS NOT NULL)
  AND NOT EXISTS (SELECT 1 FROM delivery_checkout_pauses d
      WHERE d.branch_id=b.id AND d.paused)
ORDER BY (z.locality_key = ?) DESC, z.id
""",
                    Long.class,
                    branchId,
                    postalCode,
                    roadCovered,
                    localityKey,
                    pinned,
                    localityKey);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryCapacityService.class,
                    "availableZoneIds(long,String,String,boolean,boolean)");
        }
    }

    /** Selects only zones whose reviewed geographic boundary contains the confirmed pin. */
    private List<Long> reviewedMatches(List<Long> ids, double latitude, double longitude) {
        long started =
                MethodTiming.start(
                        DeliveryCapacityService.class, "reviewedMatches(List<Long>,double,double)");
        try {
            return ids.stream()
                    .filter(id -> boundaries.containsReviewed(id, latitude, longitude))
                    .toList();
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryCapacityService.class,
                    "reviewedMatches(List<Long>,double,double)");
        }
    }

    /** Advisory pin check before browsing; never claims stock or reserves a rider. */
    public LocationAvailability locationAvailability(LocationRequest request) {
        long started =
                MethodTiming.start(
                        DeliveryCapacityService.class, "locationAvailability(LocationRequest)");
        try {
            requireEnabled();
            double latitude = request.latitude();
            double longitude = request.longitude();
            if (!Double.isFinite(latitude)
                    || Math.abs(latitude) > 90
                    || !Double.isFinite(longitude)
                    || Math.abs(longitude) > 180)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Choose a valid delivery pin.");
            boolean roadPilot = topology != null && topology.pilot(request.branchId());
            Long operatingZone = roadPilot ? topology.operatingZone(request.branchId()) : null;
            var ids =
                    jdbc.queryForList(
                            """
SELECT z.id FROM delivery_zones z JOIN branches b ON b.id=z.branch_id
WHERE z.branch_id=? AND (z.postal_code=? OR ?) AND z.active AND b.active
ORDER BY z.id
""",
                            Long.class,
                            request.branchId(),
                            request.postalCode(),
                            roadPilot);
            if (operatingZone != null
                    ? !ids.contains(operatingZone)
                    : reviewedMatches(ids, latitude, longitude).isEmpty()) {
                if (roadPilot) {
                    var coverage =
                            topology.check(
                                    latitude, longitude, null, request.branchId(), List.of());
                    if (!coverage.candidates().isEmpty())
                        return new LocationAvailability(true, false, false, "ZONE_SETUP_REQUIRED");
                    if ("TRANSIT_LIMIT".equals(coverage.status()))
                        return new LocationAvailability(false, false, false, "TRANSIT_LIMIT");
                    if ("PIN_UNREACHABLE".equals(coverage.status()))
                        return new LocationAvailability(false, false, false, "PIN_UNREACHABLE");
                    if ("ROUTING_UNAVAILABLE".equals(coverage.status())
                            || "UNVERIFIED_COVERAGE".equals(coverage.status()))
                        throw new ResponseStatusException(
                                HttpStatus.SERVICE_UNAVAILABLE,
                                "Could not verify delivery coverage.");
                }
                return new LocationAvailability(false, false);
            }
            var availableIds =
                    availableZoneIds(request.branchId(), request.postalCode(), "", true, roadPilot);
            var matches =
                    operatingZone == null
                            ? reviewedMatches(availableIds, latitude, longitude)
                            : availableIds.stream().filter(operatingZone::equals).toList();
            // A paused or closed area is still geographic coverage; it must not mask an
            // overlapping operational area, and ambiguous operational policies remain unavailable.
            if (matches.isEmpty()) {
                if (operatingZone != null
                        && !topology.coversPublished(request.branchId(), latitude, longitude))
                    return new LocationAvailability(false, false);
                // A reviewed legacy boundary establishes geographic context only. Temporarily
                // closed or paused branches must never reach the operational routing lookup,
                // which intentionally excludes them. No road eligibility or capacity is promised.
                boolean operational =
                        Boolean.TRUE.equals(
                                jdbc.queryForObject(
                                        "SELECT operational FROM branches WHERE id=?",
                                        Boolean.class,
                                        request.branchId()));
                return new LocationAvailability(
                        true, false, false, operational ? "PAUSED" : "CLOSED");
            }
            if (matches.size() != 1) return new LocationAvailability(true, false);
            var roadResult =
                    topology != null && topology.pilot(request.branchId())
                            ? topology.check(
                                    latitude, longitude, null, request.branchId(), List.of())
                            : null;
            if (roadResult != null && roadResult.candidates().isEmpty()) {
                if ("TRANSIT_LIMIT".equals(roadResult.status()))
                    return new LocationAvailability(false, false, false, "TRANSIT_LIMIT");
                if ("PIN_UNREACHABLE".equals(roadResult.status()))
                    return new LocationAvailability(false, false, false, "PIN_UNREACHABLE");
                if ("ROUTING_UNAVAILABLE".equals(roadResult.status())
                        || "UNVERIFIED_COVERAGE".equals(roadResult.status()))
                    throw new ResponseStatusException(
                            HttpStatus.SERVICE_UNAVAILABLE, "Could not verify delivery coverage.");
                return new LocationAvailability(false, false);
            }
            var road = roadResult == null ? null : roadResult.candidates().getFirst();
            if (!economics.pricingFeasible(
                    road, DeliveryEconomicsService.branchSurcharge(jdbc, request.branchId())))
                return new LocationAvailability(true, false, false, "PRICING_UNAVAILABLE");
            var now = LocalDateTime.now(inventoryClock);
            boolean scheduled = request.preferredArrival() != null;
            LocalDate date = scheduled ? request.serviceDate() : now.toLocalDate();
            if (date == null
                    || date.isBefore(now.toLocalDate())
                    || date.isAfter(now.toLocalDate().plusDays(30))
                    || date.isAfter(now.toLocalDate()) && !flags.isPlannedDeliveryProduction()
                    || scheduled && !date.atTime(request.preferredArrival()).isAfter(now))
                return new LocationAvailability(true, false);
            long transit = road == null ? 0 : road.travelSeconds() + road.preparationMins() * 60L;
            long paymentLead =
                    paymentRouting.activeProvider() == PaymentProviderType.PHONEPE
                            ? phonePe.minimumCheckoutSeconds()
                                    + PHONEPE_CHECKOUT_HANDOFF.toSeconds()
                            : 0;
            boolean available =
                    Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    """
SELECT EXISTS (
 SELECT 1 FROM delivery_capacity_windows w JOIN delivery_zones z ON z.id=w.zone_id
 JOIN branches b ON b.id=z.branch_id
 WHERE z.id=? AND w.service_date=? AND NOT w.paused AND w.reserved_count<w.rider_capacity
 AND NOT z.rider_paused AND b.operational
 AND (? OR (?::time >= b.opening_time AND ?::time < b.closing_time
 AND ?::time >= z.opens_at AND ?::time < z.closes_at))
 AND (NOT ? OR (?::time >= w.starts_at AND ?::time < w.ends_at))
 AND w.starts_at>=z.opens_at AND w.ends_at<=z.closes_at
 AND w.starts_at>=b.opening_time AND w.ends_at<=b.closing_time
 AND ?::timestamp < w.service_date+w.ends_at
 AND (? OR ?::timestamp < w.service_date+w.starts_at)
 AND EXISTS (SELECT 1 FROM delivery_zone_products zp
 JOIN branch_products bp ON bp.branch_id=b.id AND bp.product_id=zp.product_id AND bp.available
 JOIN products p ON p.id=zp.product_id AND p.active JOIN categories c ON c.id=p.category_id AND c.active
 WHERE zp.zone_id=z.id)
 AND NOT EXISTS (SELECT 1 FROM branch_order_acceptance_settings a WHERE a.branch_id=b.id AND a.paused_at IS NOT NULL)
 AND NOT EXISTS (SELECT 1 FROM delivery_checkout_pauses d WHERE d.branch_id=b.id AND d.paused)
 AND (NOT ? OR (SELECT count(*) FROM delivery_rider_availability a
 JOIN delivery_pilot_riders r ON r.id=a.rider_id AND r.active AND r.branch_id=b.id
 WHERE a.window_id=w.id AND a.available)>w.reserved_count))
""",
                                    Boolean.class,
                                    matches.getFirst(),
                                    Date.valueOf(date),
                                    scheduled,
                                    Time.valueOf(now.toLocalTime()),
                                    Time.valueOf(now.toLocalTime()),
                                    Time.valueOf(now.toLocalTime()),
                                    Time.valueOf(now.toLocalTime()),
                                    scheduled,
                                    Time.valueOf(
                                            scheduled
                                                    ? request.preferredArrival()
                                                    : now.toLocalTime()),
                                    Time.valueOf(
                                            scheduled
                                                    ? request.preferredArrival()
                                                    : now.toLocalTime()),
                                    now.plusSeconds(transit + paymentLead),
                                    road != null,
                                    now.plusSeconds(paymentLead),
                                    flags.isDeliveryDispatchPilot()));
            if (!available) {
                LocalTime time = scheduled ? request.preferredArrival() : now.toLocalTime();
                boolean withinHours =
                        Boolean.TRUE.equals(
                                jdbc.queryForObject(
                                        """
SELECT ?::time >= b.opening_time AND ?::time < b.closing_time
 AND ?::time >= z.opens_at AND ?::time < z.closes_at
FROM delivery_zones z JOIN branches b ON b.id=z.branch_id WHERE z.id=?
""",
                                        Boolean.class,
                                        Time.valueOf(time),
                                        Time.valueOf(time),
                                        Time.valueOf(time),
                                        Time.valueOf(time),
                                        matches.getFirst()));
                return new LocationAvailability(true, false, false, withinHours ? null : "CLOSED");
            }
            long zoneId = matches.getFirst();
            var locality =
                    jdbc.queryForObject(
                            "SELECT locality_key FROM delivery_zones WHERE id=?",
                            String.class,
                            zoneId);
            var portions =
                    jdbc.query(
                            """
SELECT p.id, p.sale_mode, p.minimum_weight_grams FROM delivery_zone_products zp
JOIN branch_products bp ON bp.branch_id=? AND bp.product_id=zp.product_id AND bp.available
JOIN products p ON p.id=zp.product_id AND p.active JOIN categories c ON c.id=p.category_id AND c.active
WHERE zp.zone_id=? ORDER BY p.id LIMIT 41
""",
                            (rs, row) ->
                                    new CreateOrderItemRequest(
                                            rs.getLong("id"),
                                            "WEIGHT".equals(rs.getString("sale_mode")) ? null : 1,
                                            "WEIGHT".equals(rs.getString("sale_mode"))
                                                    ? rs.getObject(
                                                            "minimum_weight_grams", Integer.class)
                                                    : null),
                            request.branchId(),
                            zoneId);
            // Use exactly the same minimum-portion eligibility as the menu, without a second
            // routing call or a reservation. Short circuit as soon as any dish is orderable.
            var probe =
                    new QuoteRequest(
                            request.branchId(),
                            locality,
                            request.postalCode(),
                            date,
                            portions,
                            latitude,
                            longitude,
                            request.preferredArrival());
            return probeLocationProducts(
                    portions,
                    group -> previewHasWindow(probe, roadResult, group, request.preferredArrival()),
                    System::nanoTime);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryCapacityService.class,
                    "locationAvailability(LocationRequest)");
        }
    }

    /**
     * Bounded advisory catalogue scan. If the budget is exhausted, coverage and coarse capacity
     * have been checked but the menu must establish individual availability.
     */
    static LocationAvailability probeLocationProducts(
            List<CreateOrderItemRequest> portions,
            Predicate<List<CreateOrderItemRequest>> eligible,
            LongSupplier ticker) {
        long started =
                MethodTiming.start(
                        DeliveryCapacityService.class,
                        "probeLocationProducts(List<CreateOrderItemRequest>,Predicate<List<CreateOrderItemRequest>>,LongSupplier)");
        try {
            long began = ticker.getAsLong();
            int probes = 0;
            for (int i = 0; i < portions.size(); i += 10) {
                var group = portions.subList(i, Math.min(i + 10, portions.size()));
                if (probes >= LOCATION_PROBE_LIMIT
                        || ticker.getAsLong() - began >= LOCATION_PROBE_NANOS)
                    return new LocationAvailability(true, false, true);
                probes++;
                if (eligible.test(group)) return new LocationAvailability(true, true);
                if (group.size() > 1)
                    for (var item : group) {
                        if (probes >= LOCATION_PROBE_LIMIT
                                || ticker.getAsLong() - began >= LOCATION_PROBE_NANOS)
                            return new LocationAvailability(true, false, true);
                        probes++;
                        if (eligible.test(List.of(item)))
                            return new LocationAvailability(true, true);
                    }
            }
            return new LocationAvailability(true, false);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryCapacityService.class,
                    "probeLocationProducts(List<CreateOrderItemRequest>,Predicate<List<CreateOrderItemRequest>>,LongSupplier)");
        }
    }

    /** Confirmed map point and selected branch; independent of the shopping cart. */
    public record LocationRequest(
            @Positive long branchId,
            @NotBlank @Pattern(regexp = "[0-9]{6}") String postalCode,
            @NotNull Double latitude,
            @NotNull Double longitude,
            LocalDate serviceDate,
            LocalTime preferredArrival) {
        public LocationRequest(
                long branchId, String postalCode, Double latitude, Double longitude) {
            this(branchId, postalCode, latitude, longitude, null, null);
        }
    }

    /**
     * Menu-check-required is not a promise of stock; the catalogue performs the remaining checks.
     */
    public record LocationAvailability(
            boolean covered, boolean availableNow, boolean menuCheckRequired, String reason) {
        public LocationAvailability(boolean covered, boolean availableNow) {
            this(covered, availableNow, false, null);
        }

        public LocationAvailability(
                boolean covered, boolean availableNow, boolean menuCheckRequired) {
            this(covered, availableNow, menuCheckRequired, null);
        }
    }

    /**
     * Read-only, bounded menu preview. Evaluate the route once per batch, then use the same
     * product, stock, service-hours and rider checks as checkout for each minimum portion.
     */
    public MenuPreview menuPreview(QuoteRequest request, LocalTime preferredArrival) {
        long started =
                MethodTiming.start(
                        DeliveryCapacityService.class, "menuPreview(QuoteRequest,LocalTime)");
        try {
            return menuPreview(request, preferredArrival, false);
        } finally {
            MethodTiming.finish(
                    started, DeliveryCapacityService.class, "menuPreview(QuoteRequest,LocalTime)");
        }
    }

    /** Return a bounded progressive result or a complete menu preview for the requested scope. */
    public MenuPreview menuPreview(
            QuoteRequest request, LocalTime preferredArrival, boolean progressive) {
        long started =
                MethodTiming.start(
                        DeliveryCapacityService.class,
                        "menuPreview(QuoteRequest,LocalTime,boolean)");
        try {
            requireEnabled();
            var today = LocalDate.now(inventoryClock);
            if (request.serviceDate().isBefore(today)
                    || request.serviceDate().isAfter(today.plusDays(30)))
                return new MenuPreview(List.of());
            boolean roadPilot = topology != null && topology.pilot(request.branchId());
            Long operatingZone = roadPilot ? topology.operatingZone(request.branchId()) : null;
            var eligible =
                    jdbc.queryForList(
                            """
SELECT DISTINCT zp.product_id FROM delivery_zone_products zp
JOIN delivery_zones z ON z.id=zp.zone_id
WHERE z.branch_id=? AND (z.postal_code=? OR ?) AND z.active AND NOT z.rider_paused
AND (?::bigint IS NULL OR z.id=?)
""",
                            Long.class,
                            request.branchId(),
                            request.postalCode(),
                            roadPilot,
                            operatingZone,
                            operatingZone);
            if (request.items().stream().noneMatch(item -> eligible.contains(item.productId())))
                return new MenuPreview(List.of());
            var road =
                    topology != null && topology.pilot(request.branchId())
                            ? topology.check(
                                    request.latitude(),
                                    request.longitude(),
                                    null,
                                    request.branchId(),
                                    List.of())
                            : null;
            if (road != null && road.candidates().isEmpty()) {
                if ("ROUTING_UNAVAILABLE".equals(road.status())
                        || "UNVERIFIED_COVERAGE".equals(road.status()))
                    throw new ResponseStatusException(
                            HttpStatus.SERVICE_UNAVAILABLE,
                            "Delivery coverage could not be verified.");
                return new MenuPreview(List.of());
            }
            if (!economics.pricingFeasible(
                    road == null ? null : road.candidates().getFirst(),
                    DeliveryEconomicsService.branchSurcharge(jdbc, request.branchId())))
                return new MenuPreview(List.of());
            var seen = new java.util.HashSet<Long>();
            var candidates =
                    request.items().stream()
                            .filter(
                                    item ->
                                            eligible.contains(item.productId())
                                                    && seen.add(item.productId()))
                            .map(
                                    item ->
                                            new CreateOrderItemRequest(
                                                    item.productId(),
                                                    item.quantity(),
                                                    item.weightGrams()))
                            .toList();
            return probeMenuProducts(
                    candidates,
                    group -> previewHasWindow(request, road, group, preferredArrival),
                    progressive,
                    System::nanoTime);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryCapacityService.class,
                    "menuPreview(QuoteRequest,LocalTime,boolean)");
        }
    }

    /**
     * Bound expensive speculative checks between calls. Always make progress, even if the first
     * group took longer than the budget; unchecked products are not unavailable.
     */
    static MenuPreview probeMenuProducts(
            List<CreateOrderItemRequest> candidates,
            java.util.function.Predicate<List<CreateOrderItemRequest>> eligible,
            boolean progressive,
            java.util.function.LongSupplier ticker) {
        long timing =
                MethodTiming.start(
                        DeliveryCapacityService.class,
                        "probeMenuProducts(List<CreateOrderItemRequest>,java.util.function.Predicate<List<CreateOrderItemRequest>>,boolean,java.util.function.LongSupplier)");
        try {
            long started = ticker.getAsLong();
            int checks = 0;
            var available = new ArrayList<Long>();
            var checked = new java.util.HashSet<Long>();
            for (int i = 0; i < candidates.size(); i += 10) {
                if (progressive
                        && !checked.isEmpty()
                        && (checks >= 12 || ticker.getAsLong() - started >= 2_000_000_000L)) break;
                var group = candidates.subList(i, Math.min(i + 10, candidates.size()));
                checks++;
                if (eligible.test(group)) {
                    group.forEach(
                            item -> {
                                available.add(item.productId());
                                checked.add(item.productId());
                            });
                } else if (group.size() == 1) {
                    checked.add(group.getFirst().productId());
                } else {
                    for (var item : group) {
                        if (progressive
                                && !checked.isEmpty()
                                && (checks >= 12 || ticker.getAsLong() - started >= 2_000_000_000L))
                            break;
                        checks++;
                        if (eligible.test(List.of(item))) available.add(item.productId());
                        checked.add(item.productId());
                    }
                }
            }
            return new MenuPreview(
                    List.copyOf(available),
                    candidates.stream()
                            .map(CreateOrderItemRequest::productId)
                            .filter(id -> !checked.contains(id))
                            .toList());
        } finally {
            MethodTiming.finish(
                    timing,
                    DeliveryCapacityService.class,
                    "probeMenuProducts(List<CreateOrderItemRequest>,java.util.function.Predicate<List<CreateOrderItemRequest>>,boolean,java.util.function.LongSupplier)");
        }
    }

    /** A shared valid interval proves eligibility for every constituent minimum portion. */
    private boolean previewHasWindow(
            QuoteRequest request,
            ZoneLookupService.Result road,
            List<CreateOrderItemRequest> items,
            LocalTime preferredArrival) {
        long started =
                MethodTiming.start(
                        DeliveryCapacityService.class,
                        "previewHasWindow(QuoteRequest,ZoneLookupService.Result,List<CreateOrderItemRequest>,LocalTime)");
        try {
            var batch =
                    new QuoteRequest(
                            request.branchId(),
                            request.locality(),
                            request.postalCode(),
                            request.serviceDate(),
                            items,
                            request.latitude(),
                            request.longitude(),
                            preferredArrival);
            try {
                var result =
                        road == null ? quote(batch, null, true) : reservationQuote(batch, road);
                return economics.pricingFeasible(
                                result.road(),
                                DeliveryEconomicsService.branchSurcharge(jdbc, request.branchId()))
                        && result.provisionalWindows().stream()
                                .anyMatch(
                                        window ->
                                                preferredArrival == null
                                                        || window.supportsArrival(
                                                                preferredArrival));
            } catch (IllegalArgumentException invalidProduct) {
                return false;
            }
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryCapacityService.class,
                    "previewHasWindow(QuoteRequest,ZoneLookupService.Result,List<CreateOrderItemRequest>,LocalTime)");
        }
    }

    /** Branch opening time and whether both branch and zone are currently open. */
    private record OperatingHours(LocalTime branchOpens, boolean openNow) {}

    /** Product identifiers with an eligible, unreserved delivery interval. */
    public record MenuPreview(List<Long> availableProductIds, List<Long> uncheckedProductIds) {
        public MenuPreview(List<Long> availableProductIds) {
            this(availableProductIds, List.of());
        }
    }

    /** Resolves the provider route before checkout takes the branch or window locks. */
    ZoneLookupService.Result checkRoad(QuoteRequest request) {
        long started = MethodTiming.start(DeliveryCapacityService.class, "checkRoad(QuoteRequest)");
        try {
            if (topology == null
                    || request == null
                    || request.items() == null
                    || request.items().isEmpty()
                    || request.items().size() > 50
                    || request.items().stream()
                            .anyMatch(
                                    item ->
                                            item == null
                                                    || item.productId() == null
                                                    || item.productId() <= 0)
                    || !topology.pilot(request.branchId())) return null;
            var products =
                    request.items().stream()
                            .map(CreateOrderItemRequest::productId)
                            .distinct()
                            .toList();
            return topology.check(
                    request.latitude(), request.longitude(), null, request.branchId(), products);
        } finally {
            MethodTiming.finish(started, DeliveryCapacityService.class, "checkRoad(QuoteRequest)");
        }
    }

    /**
     * Revalidates the preflight against current delivery policy without another provider request.
     */
    Quote reservationQuote(QuoteRequest request, ZoneLookupService.Result road) {
        long started =
                MethodTiming.start(
                        DeliveryCapacityService.class,
                        "reservationQuote(QuoteRequest,ZoneLookupService.Result)");
        try {
            boolean pilot = topology != null && topology.pilot(request.branchId());
            if (pilot != (road != null))
                return unavailable("Delivery coverage changed. Review delivery again.");
            if (!pilot || road.candidates().isEmpty()) return quote(request, road, true);
            var offer =
                    topology.revalidate(
                            road.candidates().getFirst(),
                            request.latitude(),
                            request.longitude(),
                            request.items().stream()
                                    .map(CreateOrderItemRequest::productId)
                                    .distinct()
                                    .toList());
            if (offer == null)
                return unavailable("Delivery coverage changed. Review delivery again.");
            return quote(
                    request,
                    new ZoneLookupService.Result("COVERED", List.of(offer), road.pickup()),
                    true);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryCapacityService.class,
                    "reservationQuote(QuoteRequest,ZoneLookupService.Result)");
        }
    }

    /** Applies current inventory, locality and window rules to a fresh or pre-evaluated route. */
    private Quote quote(
            QuoteRequest request, ZoneLookupService.Result roadCheck, boolean prechecked) {
        long started =
                MethodTiming.start(
                        DeliveryCapacityService.class,
                        "quote(QuoteRequest,ZoneLookupService.Result,boolean)");
        try {
            requireEnabled();
            if (request.items() == null || request.items().isEmpty() || request.items().size() > 50)
                return unavailable("Add products before checking delivery capability.");
            if (request.items().stream()
                    .anyMatch(
                            item ->
                                    item == null
                                            || item.productId() == null
                                            || item.productId() <= 0))
                return unavailable("Review the items in your cart.");
            LocalDateTime businessNow = LocalDateTime.now(inventoryClock);
            LocalDate today = businessNow.toLocalDate();
            if (request.serviceDate() == null
                    || request.serviceDate().isBefore(today)
                    || request.serviceDate().isAfter(today.plusDays(30)))
                return unavailable("Choose a date within the next 30 IST business days.");
            // The payment page opens in a separate request after reservation. Leave time for
            // that handoff above the provider minimum. The hold rechecks this under the lock.
            if (Boolean.TRUE.equals(
                    jdbc.queryForObject(
                            "SELECT EXISTS(SELECT 1 FROM delivery_checkout_pauses WHERE branch_id=?"
                                    + " AND paused)",
                            Boolean.class,
                            request.branchId()))) {
                return unavailable(
                        "This branch has paused new delivery orders. Choose pickup or try again"
                                + " later.");
            }
            boolean phonePeActive = paymentRouting.activeProvider() == PaymentProviderType.PHONEPE;
            LocalDateTime firstPayableStart =
                    phonePeActive
                            ? businessNow
                                    .plusSeconds(phonePe.minimumCheckoutSeconds())
                                    .plus(PHONEPE_CHECKOUT_HANDOFF)
                            : businessNow.plusNanos(1);
            boolean future = request.serviceDate().isAfter(today);
            if (future && !flags.isPlannedDeliveryProduction())
                return unavailable(
                        "Future delivery is not available yet. Choose today's eligible window or"
                                + " pickup.");
            List<Long> productIds =
                    request.items().stream()
                            .map(CreateOrderItemRequest::productId)
                            .distinct()
                            .toList();
            if (productIds.size() != request.items().size())
                return unavailable("Choose each item only once.");
            // When reviewed boundaries are enabled, the confirmed pin rather than the spelling
            // of the locality may identify a zone within the same branch and postal code.
            // Never infer a radius or reuse pickup slots.
            String localityKey = DeliveryZoneService.canonical(request.locality());
            ZoneLookupService.Result spatial = prechecked ? roadCheck : checkRoad(request);
            if (spatial != null && spatial.candidates().isEmpty()) {
                return new Quote(
                        List.of(),
                        false,
                        switch (spatial.status()) {
                            case "OUTSIDE_DELIVERY_ZONE" ->
                                    "This pin is outside our delivery area. You can still choose"
                                            + " pickup.";
                            case "PIN_UNREACHABLE" ->
                                    "Choose an accessible entrance on the map, or select pickup.";
                            case "TRANSIT_LIMIT" ->
                                    "The ride is too long for this cart. Choose pickup or review"
                                            + " your items.";
                            default ->
                                    "We couldn't confirm the route to this pin. Try again or choose"
                                            + " pickup.";
                        },
                        List.of(),
                        spatial.status(),
                        spatial.pickup(),
                        null);
            }
            ZoneLookupService.Offer road = spatial == null ? null : spatial.candidates().getFirst();
            boolean requiresBoundary = flags.isDeliveryAddressBoundaries() || road != null;
            boolean pinned =
                    requiresBoundary && request.latitude() != null && request.longitude() != null;
            var zoneIds =
                    availableZoneIds(
                            request.branchId(),
                            request.postalCode(),
                            localityKey,
                            pinned,
                            road != null);
            if (pinned) {
                // The linked operating zone uses verified road geometry. Without an explicit
                // link, retain the reviewed legacy boundary and reject ambiguous matches.
                Long operatingZone =
                        road == null || topology == null
                                ? null
                                : topology.operatingZone(request.branchId());
                var matching =
                        operatingZone == null
                                ? reviewedMatches(zoneIds, request.latitude(), request.longitude())
                                : zoneIds.stream().filter(operatingZone::equals).toList();
                if (matching.size() > 1)
                    return unavailable("Multiple areas match this pin. Contact the branch.");
                zoneIds = matching;
            }
            if (zoneIds.isEmpty()) {
                return new Quote(
                        List.of(),
                        false,
                        "We could not match this address to an active delivery area. Check your"
                                + " map pin or choose pickup.",
                        List.of(),
                        spatial == null ? null : "ZONE_SETUP_REQUIRED",
                        spatial == null ? null : spatial.pickup(),
                        null);
            }
            Long zoneId = zoneIds.getFirst();
            if (requiresBoundary && !pinned)
                return unavailable("Choose your delivery location on the map.");
            // Modern ASAP browsing and checkout use the same current operating-hours rule as
            // the location check. Scheduled arrivals and the legacy flow retain their window rules.
            boolean modernStorefront =
                    flags.isFuturisticStorefrontV2() || flags.isCheckoutExperienceV2();
            boolean modernCurrentMenu = pinned && modernStorefront;
            var openingTimes =
                    jdbc.query(
                            """
SELECT b.opening_time, (?::time >= b.opening_time AND ?::time < b.closing_time
 AND ?::time >= z.opens_at AND ?::time < z.closes_at)
FROM delivery_zones z JOIN branches b ON b.id=z.branch_id
WHERE b.id=? AND z.id=? AND b.opening_time IS NOT NULL AND b.closing_time IS NOT NULL
""",
                            (rs, row) ->
                                    new OperatingHours(
                                            rs.getTime(1).toLocalTime(), rs.getBoolean(2)),
                            Time.valueOf(businessNow.toLocalTime()),
                            Time.valueOf(businessNow.toLocalTime()),
                            Time.valueOf(businessNow.toLocalTime()),
                            Time.valueOf(businessNow.toLocalTime()),
                            request.branchId(),
                            zoneId);
            if (openingTimes.isEmpty())
                return unavailable(
                        "Delivery is not set up for this branch yet. Choose pickup or try later.");
            var hours = openingTimes.getFirst();
            if (modernCurrentMenu
                    && !future
                    && request.preferredArrival() == null
                    && !hours.openNow())
                return unavailable("Delivery is currently closed. Choose another time or pickup.");
            var opensAt = request.serviceDate().atTime(hours.branchOpens());
            var eligibleProducts =
                    jdbc.queryForList(
                            """
SELECT DISTINCT zp.product_id FROM delivery_zone_products zp
JOIN branch_products bp ON bp.branch_id = ? AND bp.product_id = zp.product_id
JOIN products p ON p.id = zp.product_id JOIN categories c ON c.id = p.category_id
WHERE zp.zone_id = ? AND zp.product_id IN (%s)
    AND bp.available AND p.active AND c.active
"""
                                    .formatted(
                                            String.join(
                                                    ",",
                                                    Collections.nCopies(productIds.size(), "?"))),
                            Long.class,
                            params(request.branchId(), zoneId, productIds));
            if (eligibleProducts.size() != productIds.size()) {
                return new Quote(
                        List.of(),
                        false,
                        "These products are not offered for delivery in this area.",
                        productIds.stream().filter(id -> !eligibleProducts.contains(id)).toList(),
                        spatial == null ? null : "PRODUCT_UNAVAILABLE",
                        spatial == null ? null : spatial.pickup(),
                        null);
            }
            var stockQuote =
                    stock.forQuote(
                            request.branchId(),
                            request.serviceDate(),
                            request.items(),
                            road == null ? 0 : road.travelSeconds() + road.handlingMins() * 60L);
            var dailyStock = stockQuote.daily();
            if (!dailyStock.available())
                return new Quote(
                        List.of(),
                        false,
                        dailyStock.reason(),
                        dailyStock.unavailableProductIds(),
                        spatial == null ? null : "STOCK_UNAVAILABLE",
                        spatial == null ? null : spatial.pickup(),
                        null);
            // ASAP is a current-menu request, not an implicit preorder for a dish whose
            // service hours have not begun. Explicit scheduled arrivals use their own interval.
            boolean currentMenuRequest = road != null || modernCurrentMenu;
            if (currentMenuRequest
                    && stockQuote.serviceIntervals() != null
                    && !future
                    && request.preferredArrival() == null
                    && (businessNow.isBefore(opensAt)
                            || stockQuote
                                    .serviceIntervals()
                                    .apply(businessNow, businessNow.plusNanos(1))
                                    .stream()
                                    .noneMatch(
                                            period ->
                                                    !businessNow.isBefore(period.start())
                                                            && businessNow.isBefore(period.end()))))
                return new Quote(
                        List.of(),
                        false,
                        "Some items are not available for delivery right now. Schedule for later"
                                + " or review your cart.",
                        List.of(),
                        spatial == null ? null : "PRODUCT_UNAVAILABLE",
                        spatial == null ? null : spatial.pickup(),
                        null);
            // A delivery window represents arrival. Preparation may begin before it opens.
            long readyAndRideSeconds =
                    road == null ? 0 : road.preparationMins() * 60L + road.travelSeconds();
            var scheduledWindows =
                    jdbc.query(
                            """
SELECT w.id, w.zone_id, w.service_date, w.starts_at, w.ends_at,
       w.rider_capacity, w.reserved_count, w.paused,
       greatest(w.service_date + w.starts_at,
                greatest(w.service_date + b.opening_time, ?::timestamp) + ? * interval '1 second') AS earliest_arrival
FROM delivery_capacity_windows w JOIN delivery_zones z ON z.id = w.zone_id
JOIN branches b ON b.id = z.branch_id
WHERE w.zone_id = ? AND w.service_date = ? AND NOT w.paused
  AND w.reserved_count < w.rider_capacity
  AND w.starts_at >= z.opens_at AND w.ends_at <= z.closes_at
  AND w.starts_at >= b.opening_time AND w.ends_at <= b.closing_time
  AND greatest(w.service_date + b.opening_time, ?::timestamp) + ? * interval '1 second'
           <= w.service_date + w.ends_at
ORDER BY w.starts_at
""",
                            (rs, row) ->
                                    new Window(
                                            rs.getLong("id"),
                                            rs.getLong("zone_id"),
                                            rs.getDate("service_date").toLocalDate(),
                                            rs.getTime("starts_at").toLocalTime(),
                                            rs.getTime("ends_at").toLocalTime(),
                                            rs.getInt("rider_capacity"),
                                            rs.getInt("reserved_count"),
                                            rs.getBoolean("paused"),
                                            rs.getTimestamp("earliest_arrival").toLocalDateTime()),
                            firstPayableStart,
                            readyAndRideSeconds,
                            zoneId,
                            Date.valueOf(request.serviceDate()),
                            businessNow,
                            readyAndRideSeconds);
            var payableWindows =
                    scheduledWindows.stream()
                            .filter(
                                    window ->
                                            !(road != null && stockQuote.serviceIntervals() != null
                                                            ? window.serviceDate()
                                                                    .atTime(window.endsAt())
                                                                    .minusSeconds(
                                                                            readyAndRideSeconds)
                                                            : latestPaymentAt(window, road))
                                                    .isBefore(firstPayableStart))
                            .toList();
            // One capacity lookup for the candidate date, rather than one query per window.
            var riderEligibleIds =
                    flags.isDeliveryDispatchPilot() && !payableWindows.isEmpty()
                            ? new java.util.HashSet<>(
                                    jdbc.queryForList(
                                            """
SELECT w.id FROM delivery_capacity_windows w
JOIN delivery_rider_availability a ON a.window_id = w.id AND a.available
JOIN delivery_pilot_riders r ON r.id = a.rider_id AND r.active AND r.branch_id = ?
WHERE w.zone_id = ? AND w.service_date = ?
GROUP BY w.id, w.reserved_count HAVING count(*) > w.reserved_count
""",
                                            Long.class,
                                            request.branchId(),
                                            zoneId,
                                            Date.valueOf(request.serviceDate())))
                            : java.util.Set.<Long>of();
            var riderWindows =
                    payableWindows.stream()
                            .filter(
                                    window ->
                                            !flags.isDeliveryDispatchPilot()
                                                    || riderEligibleIds.contains(window.id()))
                            .toList();
            var windows =
                    riderWindows.stream()
                            .map(
                                    window ->
                                            planWindow(
                                                    window,
                                                    stockQuote,
                                                    road,
                                                    firstPayableStart,
                                                    request.preferredArrival(),
                                                    opensAt))
                            .filter(java.util.Objects::nonNull)
                            .toList();
            String notice;
            if (!windows.isEmpty()) {
                notice =
                        "Delivery windows are available. Stock and rider capacity are"
                                + " rechecked when you confirm your order.";
            } else {
                // Do not log pins, contact details, or basket contents. These counts identify
                // the exact zone and filter that rejected a quote, without exposing customer data.
                log.info(
                        "delivery_capacity_unavailable branchId={} zoneId={} date={} "
                                + "scheduled={} payable={} riderEligible={} stockEligible={}",
                        request.branchId(),
                        zoneId,
                        request.serviceDate(),
                        scheduledWindows.size(),
                        payableWindows.size(),
                        riderWindows.size(),
                        windows.size());
                if (scheduledWindows.isEmpty()) {
                    notice =
                            "No open delivery times fit this area's hours and preparation time."
                                    + " Choose another date or pickup.";
                } else if (payableWindows.isEmpty()) {
                    notice =
                            "It is too late to pay for the remaining delivery times."
                                    + " Choose another date or pickup.";
                } else if (riderWindows.isEmpty()) {
                    notice =
                            "No rider is available for the remaining delivery times."
                                    + " Choose another date or pickup.";
                } else {
                    notice =
                            "Your items cannot be prepared in the remaining delivery times."
                                    + " Choose another date, review your cart or choose pickup.";
                }
            }
            return new Quote(
                    windows,
                    false,
                    notice,
                    List.of(),
                    spatial == null
                            ? null
                            : windows.isEmpty() ? "CAPACITY_UNAVAILABLE" : spatial.status(),
                    spatial == null ? null : spatial.pickup(),
                    road,
                    null,
                    null,
                    windows.stream()
                            .collect(
                                    java.util.stream.Collectors.toUnmodifiableMap(
                                            Window::id,
                                            window ->
                                                    latestPaymentAt(window, road)
                                                            .minus(
                                                                    Duration.between(
                                                                            businessNow,
                                                                            firstPayableStart)))));
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryCapacityService.class,
                    "quote(QuoteRequest,ZoneLookupService.Result,boolean)");
        }
    }

    /** Requires enabled. */
    private void requireEnabled() {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryCapacityService.class, "requireEnabled()");
        try {
            if (!enabled())
                throw new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Delivery capacity is disabled.");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, DeliveryCapacityService.class, "requireEnabled()");
        }
    }

    /**
     * Returns unavailable information for delivery capacity.
     *
     * @param notice the notice supplied to this method
     * @return the {@code Quote} result
     */
    private static Quote unavailable(String notice) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryCapacityService.class, "unavailable(String)");
        try {
            return new Quote(List.of(), false, notice);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryCapacityService.class,
                    "unavailable(String)");
        }
    }

    /**
     * Returns params information for delivery capacity.
     *
     * @param branchId the branch id supplied to this method
     * @param zoneId the zone id supplied to this method
     * @param productIds the product ids supplied to this method
     * @return the value of {@code values}
     */
    private static Object[] params(long branchId, long zoneId, List<Long> productIds) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryCapacityService.class, "params(long,long,List<Long>)");
        try {
            Object[] values = new Object[productIds.size() + 2];
            values[0] = branchId;
            values[1] = zoneId;
            for (int i = 0; i < productIds.size(); i++) values[i + 2] = productIds.get(i);
            return values;
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryCapacityService.class,
                    "params(long,long,List<Long>)");
        }
    }

    /**
     * Immutable window configuration data contract.
     *
     * @param serviceDate the service date
     * @param startsAt the starts at
     * @param endsAt the ends at
     * @param riderCapacity the rider capacity
     * @param paused the paused
     */
    public record WindowConfiguration(
            @NotNull LocalDate serviceDate,
            @NotNull LocalTime startsAt,
            @NotNull LocalTime endsAt,
            @Min(1) @Max(1000) int riderCapacity,
            boolean paused) {}

    /** Resolves a feasible subinterval for routed delivery; retains legacy unrouted rules. */
    private Window planWindow(
            Window window,
            DeliveryStockCheck.QuoteStock stock,
            ZoneLookupService.Offer road,
            LocalDateTime firstPayableStart,
            LocalTime preference,
            LocalDateTime opensAt) {
        long started =
                MethodTiming.start(
                        DeliveryCapacityService.class,
                        "planWindow(Window,DeliveryStockCheck.QuoteStock,ZoneLookupService.Offer,LocalDateTime,LocalTime,LocalDateTime)");
        try {
            if (road == null || stock.serviceIntervals() == null) {
                if (!stock.windowAvailable().test(window.startsAt(), window.endsAt())
                        || latestPaymentAt(window, road).isBefore(firstPayableStart)) return null;
                var legacy = window.withStockArrival(stock.earliestArrival());
                return legacy.earliestArrivalAt()
                                        .isAfter(window.serviceDate().atTime(window.endsAt()))
                                || preference != null && !legacy.supportsArrival(preference)
                        ? null
                        : legacy;
            }
            long preparation =
                    Math.max(
                            stock.productionLeadSeconds(),
                            (road.preparationMins() - road.handlingMins()) * 60L);
            long travel = ((road.travelSeconds() + 59L) / 60L) * 60L;
            long transit = travel + road.handlingMins() * 60L;
            long duration = preparation + transit;
            var start = window.serviceDate().atTime(window.startsAt());
            var end = window.serviceDate().atTime(window.endsAt());
            var from = start.minusSeconds(duration);
            if (from.toLocalDate().isBefore(window.serviceDate()))
                from = window.serviceDate().atStartOfDay();
            if (from.isBefore(opensAt)) from = opensAt;
            var payableFrom = opensAt.isAfter(firstPayableStart) ? opensAt : firstPayableStart;
            var plan =
                    DeliveryTiming.select(
                            new DeliveryTiming.Interval(start, end),
                            stock.serviceIntervals().apply(from, end),
                            payableFrom,
                            stock.earliestArrival() == null
                                    ? null
                                    : stock.earliestArrival()
                                            .plusSeconds(travel - road.travelSeconds()),
                            preparation,
                            transit,
                            preference == null ? null : window.serviceDate().atTime(preference));
            if (plan == null) return null;
            return new Window(
                    window.id(),
                    window.zoneId(),
                    window.serviceDate(),
                    plan.start().toLocalTime(),
                    plan.end().toLocalTime(),
                    window.riderCapacity(),
                    window.reservedCount(),
                    window.paused(),
                    plan.earliest(),
                    plan);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryCapacityService.class,
                    "planWindow(Window,DeliveryStockCheck.QuoteStock,ZoneLookupService.Offer,LocalDateTime,LocalTime,LocalDateTime)");
        }
    }

    /** Latest payment time that preserves both the window start and the routed arrival promise. */
    static LocalDateTime latestPaymentAt(Window window, ZoneLookupService.Offer road) {
        long started =
                MethodTiming.start(
                        DeliveryCapacityService.class,
                        "latestPaymentAt(Window,ZoneLookupService.Offer)");
        try {
            if (window.plan() != null)
                return window.plan()
                        .end()
                        .minusSeconds(
                                window.plan().preparationSeconds()
                                        + window.plan().transitSeconds());
            var startsAt = window.serviceDate().atTime(window.startsAt());
            if (road == null) return startsAt;
            var latest =
                    window.serviceDate()
                            .atTime(window.endsAt())
                            .minusSeconds(road.preparationMins() * 60L + road.travelSeconds());
            return latest.isBefore(startsAt) ? latest : startsAt;
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryCapacityService.class,
                    "latestPaymentAt(Window,ZoneLookupService.Offer)");
        }
    }

    /**
     * Immutable window data contract.
     *
     * @param id the id
     * @param zoneId the zone id
     * @param serviceDate the service date
     * @param startsAt the starts at
     * @param endsAt the ends at
     * @param riderCapacity the rider capacity
     * @param reservedCount the reserved count
     * @param paused the paused
     */
    public record Window(
            long id,
            long zoneId,
            LocalDate serviceDate,
            LocalTime startsAt,
            LocalTime endsAt,
            int riderCapacity,
            int reservedCount,
            boolean paused,
            LocalDateTime earliestArrivalAt,
            @com.fasterxml.jackson.annotation.JsonIgnore DeliveryTiming.Plan plan) {
        public Window(
                long id,
                long zoneId,
                LocalDate serviceDate,
                LocalTime startsAt,
                LocalTime endsAt,
                int riderCapacity,
                int reservedCount,
                boolean paused,
                LocalDateTime earliestArrivalAt) {
            this(
                    id,
                    zoneId,
                    serviceDate,
                    startsAt,
                    endsAt,
                    riderCapacity,
                    reservedCount,
                    paused,
                    earliestArrivalAt,
                    null);
        }

        public Window(
                long id,
                long zoneId,
                LocalDate serviceDate,
                LocalTime startsAt,
                LocalTime endsAt,
                int riderCapacity,
                int reservedCount,
                boolean paused) {
            this(
                    id,
                    zoneId,
                    serviceDate,
                    startsAt,
                    endsAt,
                    riderCapacity,
                    reservedCount,
                    paused,
                    null);
        }

        /** Applies the later of routed payment readiness and approved stock readiness. */
        Window withStockArrival(LocalDateTime stockArrival) {
            long started =
                    MethodTiming.start(
                            DeliveryCapacityService.Window.class,
                            "withStockArrival(LocalDateTime)");
            try {
                if (stockArrival == null
                        || (earliestArrivalAt != null && !stockArrival.isAfter(earliestArrivalAt)))
                    return this;
                return new Window(
                        id,
                        zoneId,
                        serviceDate,
                        startsAt,
                        endsAt,
                        riderCapacity,
                        reservedCount,
                        paused,
                        stockArrival);
            } finally {
                MethodTiming.finish(
                        started,
                        DeliveryCapacityService.Window.class,
                        "withStockArrival(LocalDateTime)");
            }
        }

        /** Checks whether the requested arrival can fit this capacity and readiness interval. */
        boolean supportsArrival(LocalTime arrival) {
            long started =
                    MethodTiming.start(
                            DeliveryCapacityService.Window.class, "supportsArrival(LocalTime)");
            try {
                return !arrival.isBefore(startsAt)
                        && arrival.isBefore(endsAt)
                        && (earliestArrivalAt == null
                                || !serviceDate.atTime(arrival).isBefore(earliestArrivalAt));
            } finally {
                MethodTiming.finish(
                        started,
                        DeliveryCapacityService.Window.class,
                        "supportsArrival(LocalTime)");
            }
        }
    }

    /**
     * Immutable quote request data contract.
     *
     * @param branchId the branch id
     * @param locality the locality
     * @param postalCode the postal code
     * @param serviceDate the service date
     * @param items the items
     * @param latitude the latitude
     * @param longitude the longitude
     */
    public record QuoteRequest(
            @Positive long branchId,
            @NotBlank @Size(min = 2, max = 120) String locality,
            @NotBlank @Pattern(regexp = "[0-9]{6}") String postalCode,
            @NotNull LocalDate serviceDate,
            @NotEmpty @Size(max = 50) List<@NotNull @Valid CreateOrderItemRequest> items,
            Double latitude,
            Double longitude,
            LocalTime preferredArrival) {
        public QuoteRequest(
                long branchId,
                String locality,
                String postalCode,
                LocalDate serviceDate,
                List<CreateOrderItemRequest> items,
                Double latitude,
                Double longitude) {
            this(branchId, locality, postalCode, serviceDate, items, latitude, longitude, null);
        }

        /**
         * Creates a quote request instance.
         *
         * @param branchId the branch id
         * @param locality the locality
         * @param postalCode the postal code
         * @param serviceDate the service date
         * @param items the items
         */
        public QuoteRequest(
                long branchId,
                String locality,
                String postalCode,
                LocalDate serviceDate,
                List<CreateOrderItemRequest> items) {
            this(branchId, locality, postalCode, serviceDate, items, null, null);
        }
    }

    /** Customer-safe outcome of an explicitly requested advisory price. */
    public enum PriceStatus {
        AVAILABLE,
        MINIMUM_NOT_MET,
        CART_CHANGED,
        DELIVERY_UNAVAILABLE
    }

    /** Public advisory pricing, calculated with the same policy as checkout. */
    public record PriceEstimate(java.math.BigDecimal subtotal, java.math.BigDecimal deliveryFee) {}

    /**
     * Immutable quote data contract.
     *
     * @param provisionalWindows the provisional windows
     * @param orderable the orderable
     * @param notice availability explanation
     * @param unavailableProductIds cart products ineligible for this quote
     */
    public record Quote(
            List<Window> provisionalWindows,
            boolean orderable,
            String notice,
            List<Long> unavailableProductIds,
            String coverageStatus,
            ZoneLookupService.Pickup pickup,
            ZoneLookupService.Offer road,
            PriceEstimate priceEstimate,
            PriceStatus priceStatus,
            java.util.Map<Long, LocalDateTime> paymentDeadlines) {
        public Quote(
                List<Window> provisionalWindows,
                boolean orderable,
                String notice,
                List<Long> unavailableProductIds,
                String coverageStatus,
                ZoneLookupService.Pickup pickup,
                ZoneLookupService.Offer road) {
            this(
                    provisionalWindows,
                    orderable,
                    notice,
                    unavailableProductIds,
                    coverageStatus,
                    pickup,
                    road,
                    null,
                    null,
                    java.util.Map.of());
        }

        public Quote(
                List<Window> provisionalWindows,
                boolean orderable,
                String notice,
                List<Long> unavailableProductIds,
                String coverageStatus,
                ZoneLookupService.Pickup pickup,
                ZoneLookupService.Offer road,
                PriceEstimate priceEstimate,
                PriceStatus priceStatus) {
            this(
                    provisionalWindows,
                    orderable,
                    notice,
                    unavailableProductIds,
                    coverageStatus,
                    pickup,
                    road,
                    priceEstimate,
                    priceStatus,
                    java.util.Map.of());
        }

        /**
         * Returns the quote with the outcome of advisory pricing, without changing capacity.
         *
         * @param estimate the calculated price, or null if not eligible
         * @param status the customer-safe pricing outcome
         * @return the enriched quote
         */
        public Quote withPriceEstimate(PriceEstimate estimate, PriceStatus status) {
            final long started =
                    MethodTiming.start(
                            DeliveryCapacityService.Quote.class,
                            "withPriceEstimate(PriceEstimate,PriceStatus)");
            try {
                return new Quote(
                        provisionalWindows,
                        orderable,
                        notice,
                        unavailableProductIds,
                        coverageStatus,
                        pickup,
                        road,
                        estimate,
                        status,
                        paymentDeadlines);
            } finally {
                MethodTiming.finish(
                        started,
                        DeliveryCapacityService.Quote.class,
                        "withPriceEstimate(PriceEstimate,PriceStatus)");
            }
        }

        public Quote(
                List<Window> provisionalWindows,
                boolean orderable,
                String notice,
                List<Long> unavailableProductIds) {
            this(provisionalWindows, orderable, notice, unavailableProductIds, null, null, null);
        }

        /**
         * Represents a quote without item-specific failures.
         *
         * @param provisionalWindows currently offered windows
         * @param orderable whether the quote alone permits ordering
         * @param notice availability explanation
         */
        public Quote(List<Window> provisionalWindows, boolean orderable, String notice) {
            this(provisionalWindows, orderable, notice, List.of());
        }
    }
}
