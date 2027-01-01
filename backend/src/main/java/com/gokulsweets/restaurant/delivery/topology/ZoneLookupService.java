package com.gokulsweets.restaurant.delivery.topology;

import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

/**
 * Shortlists with boundary-inclusive geometry, then verifies the outbound route for the exact pin.
 */
@Service
@RequiredArgsConstructor
public class ZoneLookupService {
    private final JdbcTemplate jdbc;
    private final RoadTopologySettings settings;
    private final TopologyRouting routing;
    // Advisory, instance-local diagnostics. No customer addresses or coordinates are retained.
    private final Map<Long, RouteHealth> routeHealth = new LinkedHashMap<>(16, 0.75f, true);
    private static final org.slf4j.Logger LOG =
            org.slf4j.LoggerFactory.getLogger(ZoneLookupService.class);

    /** Latest live route check for the published coverage revision. */
    private record RouteHealth(UUID version, String status, long checkedAt, long lastWarningAt) {}

    /**
     * Records the latest branch result without allowing older concurrent checks to overwrite it.
     */
    synchronized void recordRouteHealth(
            long branch, UUID version, long checkedAt, TopologyRouting.RouteAttempt attempt) {
        long started =
                MethodTiming.start(
                        ZoneLookupService.class,
                        "recordRouteHealth(long,UUID,long,TopologyRouting.RouteAttempt)");
        try {
            String status =
                    attempt.merchantAccessFailed()
                            ? "MERCHANT_ACCESS_FAILED"
                            : attempt.ride().isPresent() || attempt.unreachable()
                                    ? "BRANCH_ACCESS_OK"
                                    : "ROUTING_UNAVAILABLE";
            var previous = routeHealth.get(branch);
            if (previous != null && previous.checkedAt() > checkedAt) return;
            long lastWarning = previous == null ? 0 : previous.lastWarningAt();
            if (!"BRANCH_ACCESS_OK".equals(status)
                    && (previous == null
                            || !status.equals(previous.status())
                            || checkedAt - lastWarning >= 60_000)) {
                LOG.warn("Delivery routing health branchId={} status={}", branch, status);
                lastWarning = checkedAt;
            }
            routeHealth.put(branch, new RouteHealth(version, status, checkedAt, lastWarning));
            while (routeHealth.size() > 256)
                routeHealth.remove(routeHealth.keySet().iterator().next());
        } finally {
            MethodTiming.finish(
                    started,
                    ZoneLookupService.class,
                    "recordRouteHealth(long,UUID,long,TopologyRouting.RouteAttempt)");
        }
    }

    /** Returns fresh branch-specific diagnostics only for the currently published geometry. */
    public synchronized Map<String, Object> recentRouteHealth(
            long branch, Object publishedVersion, Object coverageStatus) {
        long started =
                MethodTiming.start(
                        ZoneLookupService.class, "recentRouteHealth(long,Object,Object)");
        try {
            var observation = routeHealth.get(branch);
            if (!"ACTIVE".equals(coverageStatus)
                    || observation == null
                    || !String.valueOf(observation.version())
                            .equals(String.valueOf(publishedVersion))
                    || System.currentTimeMillis() - observation.checkedAt() > 900_000)
                return Map.of("live_route_status", "NOT_CHECKED");
            return Map.of(
                    "live_route_status",
                    observation.status(),
                    "live_route_checked_at_ms",
                    observation.checkedAt());
        } finally {
            MethodTiming.finish(
                    started, ZoneLookupService.class, "recentRouteHealth(long,Object,Object)");
        }
    }

    private static final String EDGE_CANDIDATES =
            """
edge_candidates AS (
 SELECT DISTINCT ON (z.version_id) z.id AS zone_id
 FROM branch_zones z JOIN branch_zone_jobs j ON j.published_id=z.version_id
 CROSS JOIN point
 WHERE z.source='AUTO_ISOCHRONE'
 AND ST_DWithin(z.geom::geography,point.g::geography,%d)
 AND NOT EXISTS (SELECT 1 FROM branch_zones special
     WHERE special.version_id=z.version_id AND special.source<>'AUTO_ISOCHRONE')
 -- Never bridge an interior hole, disabled tier or operator-drawn boundary.
 AND NOT EXISTS (
     SELECT 1 FROM branch_zones occupied
     CROSS JOIN LATERAL ST_Dump(occupied.geom) AS part
     WHERE occupied.version_id=z.version_id
     AND ST_Covers(ST_MakePolygon(ST_ExteriorRing(part.geom)),point.g)
 )
 ORDER BY z.version_id,ST_Distance(z.geom::geography,point.g::geography),z.tier
)
"""
                    .formatted(ValhallaTopologyRouting.MAX_ACCESS_METRES);

    /** An advisory match. Pricing and capacity are checked again by checkout. */
    public record Offer(
            long branchId,
            String branchName,
            UUID version,
            int tier,
            BigDecimal fee,
            BigDecimal minimum,
            int maxRideMins,
            long travelSeconds,
            int preparationMins,
            boolean shared,
            int handlingMins,
            boolean publishedTierPricing) {
        public Offer(
                long branchId,
                String branchName,
                UUID version,
                int tier,
                BigDecimal fee,
                BigDecimal minimum,
                int maxRideMins,
                long travelSeconds,
                int preparationMins,
                boolean shared,
                int handlingMins) {
            this(
                    branchId,
                    branchName,
                    version,
                    tier,
                    fee,
                    minimum,
                    maxRideMins,
                    travelSeconds,
                    preparationMins,
                    shared,
                    handlingMins,
                    false);
        }

        public Offer(
                long branchId,
                String branchName,
                UUID version,
                int tier,
                BigDecimal fee,
                BigDecimal minimum,
                int maxRideMins,
                long travelSeconds,
                int preparationMins,
                boolean shared) {
            this(
                    branchId,
                    branchName,
                    version,
                    tier,
                    fee,
                    minimum,
                    maxRideMins,
                    travelSeconds,
                    preparationMins,
                    shared,
                    preparationMins);
        }
    }

    /** Public outcome deliberately excludes branch geometry and any submitted coordinates. */
    public record Result(String status, List<Offer> candidates, Pickup pickup) {}

    /** Nearest operational pickup suggestion. Any pickup slot is confirmed by the pickup flow. */
    public record Pickup(
            long branchId, String branchName, String openingTime, String closingTime) {}

    /** Captures a covered tier and its current pricing and routing constraints. */
    private record Candidate(
            long id,
            String name,
            UUID version,
            int tier,
            BigDecimal fee,
            BigDecimal minimum,
            int maxRide,
            TopologyRouting.Point origin,
            int preparation,
            boolean shared,
            boolean publishedTierPricing) {}

    /** Reads whether the selected branch uses live routing, independent of other branches. */
    public boolean pilot(long branch) {
        long started = MethodTiming.start(ZoneLookupService.class, "pilot(long)");
        try {
            return settings.ready()
                    && Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS (SELECT 1 FROM branch_zone_policy WHERE"
                                            + " branch_id=? AND mode='PILOT')",
                                    Boolean.class,
                                    branch));
        } finally {
            MethodTiming.finish(started, ZoneLookupService.class, "pilot(long)");
        }
    }

    /** Optional operating policy explicitly linked to published road geography. */
    public Long operatingZone(long branch) {
        long started = MethodTiming.start(ZoneLookupService.class, "operatingZone(long)");
        try {
            if (!settings.ready()) return null;
            return jdbc
                    .query(
                            "SELECT operating_zone_id FROM branch_zone_policy WHERE branch_id=?"
                                    + " AND mode='PILOT' AND operating_zone_id IS NOT NULL",
                            (rs, row) -> rs.getObject(1, Long.class),
                            branch)
                    .stream()
                    .findFirst()
                    .orElse(null);
        } finally {
            MethodTiming.finish(started, ZoneLookupService.class, "operatingZone(long)");
        }
    }

    /** Geographic context only, including temporarily closed branches; never a route promise. */
    public boolean coversPublished(long branch, double lat, double lng) {
        long started =
                MethodTiming.start(ZoneLookupService.class, "coversPublished(long,double,double)");
        try {
            return settings.verified()
                    && Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    """
WITH point AS (SELECT ST_SetSRID(ST_MakePoint(?,?),4326) AS g), %s
SELECT EXISTS (
 SELECT 1 FROM branch_zone_jobs j JOIN branch_zone_versions v ON v.id=j.published_id
 JOIN branches b ON b.id=j.branch_id JOIN branch_zones z ON z.version_id=v.id
 LEFT JOIN branch_zone_tiers t ON t.branch_id=b.id AND t.tier=z.tier
 WHERE b.id=? AND b.active AND v.expires_at>now() AND v.profile=?
 AND ST_Equals(v.origin,ST_SetSRID(ST_MakePoint(b.longitude,b.latitude),4326))
 AND z.source<>'FALLBACK_BUFFER' AND coalesce(t.enabled,true)
 AND (ST_Covers(z.geom,(SELECT g FROM point)) OR z.id IN (SELECT zone_id FROM edge_candidates)))
"""
                                            .formatted(EDGE_CANDIDATES),
                                    Boolean.class,
                                    lng,
                                    lat,
                                    branch,
                                    settings.revision()));
        } finally {
            MethodTiming.finish(
                    started, ZoneLookupService.class, "coversPublished(long,double,double)");
        }
    }

    /** Checks a chosen branch or returns bounded network candidates without reserving capacity. */
    public Result check(Double lat, Double lng, Integer hint, Long branch, List<Long> products) {
        long started =
                MethodTiming.start(
                        ZoneLookupService.class, "check(Double,Double,Integer,Long,List<Long>)");
        try {
            return evaluate(lat, lng, hint, branch, products, false);
        } finally {
            MethodTiming.finish(
                    started,
                    ZoneLookupService.class,
                    "check(Double,Double,Integer,Long,List<Long>)");
        }
    }

    /** Simulates published coverage for a branch whose customer checkout is still on baseline. */
    public Result shadow(Double lat, Double lng, long branch, List<Long> products) {
        long started =
                MethodTiming.start(
                        ZoneLookupService.class, "shadow(Double,Double,long,List<Long>)");
        try {
            return evaluate(lat, lng, null, branch, products, true);
        } finally {
            MethodTiming.finish(
                    started, ZoneLookupService.class, "shadow(Double,Double,long,List<Long>)");
        }
    }

    /** Reads a version, verifies the route and applies the strictest transit rule. */
    private Result evaluate(
            Double lat,
            Double lng,
            Integer hint,
            Long branch,
            List<Long> products,
            boolean shadow) {
        long started =
                MethodTiming.start(
                        ZoneLookupService.class,
                        "evaluate(Double,Double,Integer,Long,List<Long>,boolean)");
        try {
            if (!settings.ready()) return new Result("BASELINE", List.of(), null);
            if (lat == null
                    || lng == null
                    || !Double.isFinite(lat)
                    || !Double.isFinite(lng)
                    || Math.abs(lat) > 90
                    || Math.abs(lng) > 180
                    || (hint != null && (hint < 1 || hint > 30)))
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Choose a valid map pin.");
            Pickup pickup = pickup(lat, lng, products);
            if (shadow ? settings.routingUrl().isBlank() : !settings.verified())
                return new Result("ROUTING_UNAVAILABLE", List.of(), pickup);
            var candidates = candidates(lat, lng, branch, shadow);
            if (candidates.isEmpty()) {
                boolean current =
                        Boolean.TRUE.equals(
                                jdbc.queryForObject(
                                        """
SELECT EXISTS (SELECT 1 FROM branch_zone_jobs j LEFT JOIN branch_zone_policy p ON j.branch_id=p.branch_id
JOIN branch_zone_versions v ON v.id=j.published_id
JOIN branches b ON b.id=j.branch_id
WHERE coalesce(p.mode,'SHADOW')=? AND b.active AND b.operational AND v.expires_at>now()
AND v.input_revision=(%s) AND (?::bigint IS NULL OR j.branch_id=?))
"""
                                                .formatted(ZoneGenerationService.BRANCH_INPUT),
                                        Boolean.class,
                                        shadow ? "SHADOW" : "PILOT",
                                        settings.revision(),
                                        branch,
                                        branch));
                return new Result(
                        current ? "OUTSIDE_DELIVERY_ZONE" : "UNVERIFIED_COVERAGE",
                        List.of(),
                        pickup);
            }
            var allowed = new ArrayList<Offer>();
            boolean missing = false;
            boolean unreachable = false;
            boolean transitLimited = false;
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                var point = new TopologyRouting.Point(lat, lng);
                var routes = new HashMap<Long, CompletableFuture<TopologyRouting.RouteAttempt>>();
                var offered = new HashSet<Long>();
                for (var candidate : candidates) {
                    routes.computeIfAbsent(
                            candidate.id(),
                            ignored ->
                                    CompletableFuture.supplyAsync(
                                            () -> {
                                                long checkedAt = System.currentTimeMillis();
                                                var attempt =
                                                        routing.deliveryRoute(
                                                                candidate.origin(), point);
                                                if (!shadow)
                                                    recordRouteHealth(
                                                            candidate.id(),
                                                            candidate.version(),
                                                            checkedAt,
                                                            attempt);
                                                return attempt;
                                            },
                                            executor));
                }
                for (var candidate : candidates) {
                    if (offered.contains(candidate.id())) continue;
                    int max = rideLimit(candidate, hint, products);
                    var attempt = routes.get(candidate.id()).join();
                    var ride = attempt.ride();
                    if (ride.isEmpty()) {
                        if (attempt.unreachable()) unreachable = true;
                        else missing = true;
                        continue;
                    }
                    long seconds = (long) Math.ceil(ride.get().seconds());
                    if (seconds <= max * 60L) {
                        offered.add(candidate.id());
                        allowed.add(
                                new Offer(
                                        candidate.id(),
                                        candidate.name(),
                                        candidate.version(),
                                        candidate.tier(),
                                        candidate.fee(),
                                        candidate.minimum(),
                                        max,
                                        seconds,
                                        preparationMinutes(candidate, products),
                                        candidate.shared(),
                                        candidate.preparation(),
                                        candidate.publishedTierPricing()));
                    } else {
                        transitLimited = true;
                    }
                }
            }
            allowed.sort(
                    Comparator.comparingLong(
                                    (Offer offer) ->
                                            offer.travelSeconds() + offer.preparationMins() * 60L)
                            .thenComparing(Offer::fee)
                            .thenComparingLong(Offer::branchId));
            return new Result(
                    !allowed.isEmpty()
                            ? "COVERED"
                            : missing
                                    ? "ROUTING_UNAVAILABLE"
                                    : transitLimited || !unreachable
                                            ? "TRANSIT_LIMIT"
                                            : "PIN_UNREACHABLE",
                    List.copyOf(allowed),
                    pickup);
        } finally {
            MethodTiming.finish(
                    started,
                    ZoneLookupService.class,
                    "evaluate(Double,Double,Integer,Long,List<Long>,boolean)");
        }
    }

    /**
     * Rechecks a route against the currently published geometry and limits without provider I/O.
     */
    public Offer revalidate(Offer road, double lat, double lng, List<Long> products) {
        long started =
                MethodTiming.start(
                        ZoneLookupService.class, "revalidate(Offer,double,double,List<Long>)");
        try {
            if (!settings.verified()) return null;
            var matches = candidates(lat, lng, road.branchId(), false);
            if (matches.isEmpty()) return null;
            var candidate =
                    matches.stream()
                            .filter(
                                    match ->
                                            road.travelSeconds()
                                                    <= rideLimit(match, null, products) * 60L)
                            .findFirst()
                            .orElse(null);
            if (candidate == null) return null;
            int max = rideLimit(candidate, null, products);
            if (!candidate.version().equals(road.version())
                    || candidate.tier() != road.tier()
                    || road.travelSeconds() > max * 60L) return null;
            return new Offer(
                    candidate.id(),
                    candidate.name(),
                    candidate.version(),
                    candidate.tier(),
                    candidate.fee(),
                    candidate.minimum(),
                    max,
                    road.travelSeconds(),
                    preparationMinutes(candidate, products),
                    candidate.shared(),
                    candidate.preparation(),
                    candidate.publishedTierPricing());
        } finally {
            MethodTiming.finish(
                    started, ZoneLookupService.class, "revalidate(Offer,double,double,List<Long>)");
        }
    }

    /** Parallel dish preparation plus the configured branch handling allowance. */
    private int preparationMinutes(Candidate candidate, List<Long> products) {
        long started =
                MethodTiming.start(
                        ZoneLookupService.class, "preparationMinutes(Candidate,List<Long>)");
        try {
            if (products.isEmpty()) return candidate.preparation();
            var ids = String.join(",", products.stream().map(String::valueOf).toList());
            Integer lead =
                    jdbc.queryForObject(
                            """
SELECT coalesce(max(p.production_lead_minutes),0)
FROM branch_inventory_policies p JOIN branch_products bp ON bp.id=p.branch_product_id
WHERE bp.branch_id=? AND bp.product_id=ANY(?::bigint[])
""",
                            Integer.class,
                            candidate.id(),
                            "{" + ids + "}");
            return Math.addExact(candidate.preparation(), lead == null ? 0 : lead);
        } finally {
            MethodTiming.finish(
                    started, ZoneLookupService.class, "preparationMinutes(Candidate,List<Long>)");
        }
    }

    /**
     * Applies the strictest branch, tier and cart limit, including the default for unclassified
     * SKUs.
     */
    private int rideLimit(Candidate candidate, Integer hint, List<Long> products) {
        long started =
                MethodTiming.start(
                        ZoneLookupService.class, "rideLimit(Candidate,Integer,List<Long>)");
        try {
            int max = Math.min(candidate.maxRide(), candidate.tier() * 10);
            if (hint != null) max = Math.min(max, hint);
            if (products.isEmpty()) return max;
            Integer skuLimit =
                    jdbc.queryForObject(
                            """
SELECT min(coalesce(l.max_ride_mins,15)) FROM unnest(?::bigint[]) AS sku(id)
LEFT JOIN branch_zone_product_limits l ON l.product_id=sku.id AND l.branch_id=?
""",
                            Integer.class,
                            "{"
                                    + String.join(
                                            ",", products.stream().map(String::valueOf).toList())
                                    + "}",
                            candidate.id());
            return skuLimit == null ? max : Math.min(max, skuLimit);
        } finally {
            MethodTiming.finish(
                    started, ZoneLookupService.class, "rideLimit(Candidate,Integer,List<Long>)");
        }
    }

    /** Picks the lower tier at a shared edge, retaining each distinct eligible branch. */
    private List<Candidate> candidates(double lat, double lng, Long branch, boolean shadow) {
        long started =
                MethodTiming.start(
                        ZoneLookupService.class, "candidates(double,double,Long,boolean)");
        try {
            return jdbc.query(
                    """
WITH point AS (SELECT ST_SetSRID(ST_MakePoint(?,?),4326) AS g),
covering AS (
 SELECT DISTINCT zone_id FROM branch_zone_partitions p CROSS JOIN point
 CROSS JOIN LATERAL unnest(p.zone_ids) AS ids(zone_id) WHERE ST_Covers(p.geom,point.g)
), %s, eligible_ids AS (SELECT zone_id FROM covering UNION SELECT zone_id FROM edge_candidates)
, live_tiers AS (
SELECT DISTINCT ON (b.id) b.id AS branch_id,b.name,v.id AS version,z.tier,coalesce(t.fee,0) AS fee,
 EXISTS(SELECT 1 FROM covering WHERE zone_id=z.id) AS exact_pin,
 coalesce(t.min_order,0) AS minimum,coalesce(p.max_ride_mins,30) AS max_ride_mins,v.origin,coalesce(p.preparation_mins,15) AS preparation_mins, coalesce(p.pricing_mode='PUBLISHED_TIER',false) AND p.mode='PILOT' AS fixed_pricing
FROM eligible_ids c JOIN branch_zones z ON z.id=c.zone_id
JOIN branch_zone_versions v ON z.version_id=v.id
JOIN branch_zone_jobs j ON j.published_id=v.id
JOIN branches b ON b.id=j.branch_id
LEFT JOIN branch_zone_policy p ON p.branch_id=b.id
LEFT JOIN branch_zone_tiers t ON t.branch_id=b.id AND t.tier=z.tier
WHERE coalesce(p.mode,'SHADOW')=? AND b.active AND b.operational AND v.expires_at>now() AND v.input_revision=(%s)
AND z.source<>'FALLBACK_BUFFER' AND COALESCE(t.enabled,true)
AND NOT EXISTS (SELECT 1 FROM delivery_checkout_pauses d WHERE d.branch_id=b.id AND d.paused)
AND NOT EXISTS (SELECT 1 FROM branch_order_acceptance_settings a WHERE a.branch_id=b.id AND a.paused_at IS NOT NULL)
ORDER BY b.id,z.tier
), network AS (SELECT *, count(*) OVER () > 1 AS shared FROM live_tiers)
, selected AS (
 SELECT network.* FROM network CROSS JOIN point WHERE (?::bigint IS NULL OR branch_id=?)
 ORDER BY origin::geography <-> point.g::geography,branch_id LIMIT 8
)
SELECT s.branch_id,s.name,s.version,eligible.tier,eligible.fee,eligible.minimum,s.max_ride_mins,
 ST_Y(s.origin),ST_X(s.origin),s.preparation_mins,s.shared,s.fixed_pricing
FROM selected s CROSS JOIN LATERAL (
 SELECT s.tier,s.fee,s.minimum
 UNION ALL
 SELECT higher.tier,coalesce(t.fee,0),coalesce(t.min_order,0)
 FROM branch_zones higher LEFT JOIN branch_zone_tiers t ON t.branch_id=s.branch_id AND t.tier=higher.tier
 WHERE higher.version_id=s.version AND higher.tier>s.tier AND s.exact_pin
 AND ST_DWithin(higher.geom::geography,(SELECT g FROM point)::geography,%d)
 AND NOT EXISTS (SELECT 1 FROM branch_zones special WHERE special.version_id=s.version AND special.source<>'AUTO_ISOCHRONE')
 AND NOT EXISTS (SELECT 1 FROM branch_zone_tiers disabled WHERE disabled.branch_id=s.branch_id
     AND disabled.tier BETWEEN s.tier AND higher.tier AND NOT disabled.enabled)
) eligible ORDER BY s.branch_id,eligible.tier
"""
                            .formatted(
                                    EDGE_CANDIDATES,
                                    ZoneGenerationService.BRANCH_INPUT,
                                    ValhallaTopologyRouting.MAX_ACCESS_METRES),
                    (rs, n) ->
                            new Candidate(
                                    rs.getLong(1),
                                    rs.getString(2),
                                    rs.getObject(3, UUID.class),
                                    rs.getInt(4),
                                    rs.getBigDecimal(5),
                                    rs.getBigDecimal(6),
                                    rs.getInt(7),
                                    new TopologyRouting.Point(rs.getDouble(8), rs.getDouble(9)),
                                    rs.getInt(10),
                                    rs.getBoolean(11),
                                    rs.getBoolean(12)),
                    lng,
                    lat,
                    shadow ? "SHADOW" : "PILOT",
                    settings.revision(),
                    branch,
                    branch);
        } finally {
            MethodTiming.finish(
                    started, ZoneLookupService.class, "candidates(double,double,Long,boolean)");
        }
    }

    /** Returns a public operational branch suggestion without disclosing stored customer pins. */
    private Pickup pickup(double lat, double lng, List<Long> products) {
        long started =
                MethodTiming.start(ZoneLookupService.class, "pickup(double,double,List<Long>)");
        try {
            var rows =
                    jdbc.query(
                            """
SELECT b.id,b.name,b.opening_time::text,b.closing_time::text FROM branches b
WHERE b.active AND b.operational AND b.latitude BETWEEN -90 AND 90 AND b.longitude BETWEEN -180 AND 180
AND NOT EXISTS (
    SELECT 1 FROM unnest(?::bigint[]) AS sku(id) WHERE NOT EXISTS (
        SELECT 1 FROM branch_products bp JOIN products p ON p.id=bp.product_id
        JOIN categories c ON c.id=p.category_id
        WHERE bp.branch_id=b.id AND bp.product_id=sku.id AND bp.available AND p.active AND c.active))
AND NOT EXISTS (SELECT 1 FROM branch_order_acceptance_settings a WHERE a.branch_id=b.id AND a.paused_at IS NOT NULL)
ORDER BY ST_SetSRID(ST_MakePoint(b.longitude,b.latitude),4326)::geography
    <-> ST_SetSRID(ST_MakePoint(?,?),4326)::geography,b.id LIMIT 1
""",
                            (rs, i) ->
                                    new Pickup(
                                            rs.getLong(1),
                                            rs.getString(2),
                                            rs.getString(3),
                                            rs.getString(4)),
                            "{"
                                    + String.join(
                                            ",", products.stream().map(String::valueOf).toList())
                                    + "}",
                            lng,
                            lat);
            return rows.isEmpty() ? null : rows.getFirst();
        } finally {
            MethodTiming.finish(
                    started, ZoneLookupService.class, "pickup(double,double,List<Long>)");
        }
    }
}
