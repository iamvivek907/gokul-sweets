package com.gokulsweets.restaurant.delivery.topology;

import com.gokulsweets.restaurant.observability.MethodTiming;

import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;

/** Uses outbound two-wheeler routes. Both pair directions are measured by the caller. */
@Component
public class ValhallaTopologyRouting implements TopologyRouting {
    static final int MAX_ACCESS_METRES = 100;
    private static final int MATRIX_BLOCK = 12;
    private static final int MAX_MATRIX_POINTS = 100;
    private static final long MATRIX_REQUEST_NANOS = Duration.ofMillis(1500).toNanos();
    private static final long MATRIX_BLOCK_NANOS = Duration.ofSeconds(3).toNanos();
    private static final int ENTRANCE_METRES = 10;
    private static final int RETRY_SEARCH_METRES = 50;
    // A known restaurant using an operator-verified routing profile may be pinned inside the
    // building.
    // Never apply this tolerance to a customer pin or a moving rider.
    private static final int MERCHANT_ENTRANCE_METRES = 50;
    private static final int MERCHANT_ACCESS_BUFFER_SECONDS = 60;
    private static final org.slf4j.Logger LOG =
            LoggerFactory.getLogger(ValhallaTopologyRouting.class);
    private final AtomicLong nextMerchantWarning = new AtomicLong();
    private final RoadTopologySettings settings;
    private final ObjectMapper mapper;
    private final HttpClient http =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(2))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();

    public ValhallaTopologyRouting(RoadTopologySettings settings, ObjectMapper mapper) {
        this.settings = settings;
        this.mapper = mapper;
    }

    /** Accepts only a complete set of minute contours from the configured Valhalla endpoint. */
    @Override
    public Map<Integer, String> contours(Point origin) {
        long started = MethodTiming.start(ValhallaTopologyRouting.class, "contours(Point)");
        try {
            var response =
                    request(
                            "/isochrone",
                            Map.of(
                                    "locations",
                                    List.of(location(origin)),
                                    "costing",
                                    settings.costing(),
                                    "polygons",
                                    true,
                                    "denoise",
                                    0,
                                    "generalize",
                                    10,
                                    "contours",
                                    List.of(
                                            Map.of("time", 10),
                                            Map.of("time", 20),
                                            Map.of("time", 30))));
            var geometries = new HashMap<Integer, String>();
            if (response.isEmpty()) return Map.of();
            for (JsonNode feature : response.get().path("features")) {
                int minutes = feature.path("properties").path("contour").asInt();
                var shape = feature.path("geometry");
                if ((minutes == 10 || minutes == 20 || minutes == 30)
                        && ("Polygon".equals(shape.path("type").asText())
                                || "MultiPolygon".equals(shape.path("type").asText()))
                        && geometries.putIfAbsent(minutes / 10, shape.toString()) != null)
                    return Map.of();
            }
            return geometries.size() == 3 ? Map.copyOf(geometries) : Map.of();
        } finally {
            MethodTiming.finish(started, ValhallaTopologyRouting.class, "contours(Point)");
        }
    }

    /** Returns only a successful route with finite positive travel measurements. */
    @Override
    public Optional<Ride> route(Point from, Point to) {
        long started = MethodTiming.start(ValhallaTopologyRouting.class, "route(Point,Point)");
        try {
            return routeWithAccess(from, to, false).ride();
        } finally {
            MethodTiming.finish(started, ValhallaTopologyRouting.class, "route(Point,Point)");
        }
    }

    /**
     * Retries branch and customer access correlation without accepting an unverified walking
     * connection.
     */
    @Override
    public RouteAttempt deliveryRoute(Point from, Point to) {
        long started =
                MethodTiming.start(ValhallaTopologyRouting.class, "deliveryRoute(Point,Point)");
        try {
            return routeWithAccess(from, to, true);
        } finally {
            MethodTiming.finish(
                    started, ValhallaTopologyRouting.class, "deliveryRoute(Point,Point)");
        }
    }

    /** A bounded, directional dispatch matrix with the same access checks as checkout. */
    public Optional<Ride[][]> dispatchMatrix(List<Point> points, int branchIndex) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class, "dispatchMatrix(List<Point>,int)");
        try {
            if (!settings.ready()
                    || !settings.verified()
                    || branchIndex < 0
                    || branchIndex >= points.size()
                    || points.isEmpty()
                    || points.size() > MAX_MATRIX_POINTS
                    || points.stream()
                            .anyMatch(
                                    p ->
                                            !Double.isFinite(p.latitude())
                                                    || !Double.isFinite(p.longitude())
                                                    || Math.abs(p.latitude()) > 90
                                                    || Math.abs(p.longitude()) > 180))
                return Optional.empty();
            int n = points.size();
            Ride[][] result = new Ride[n][n];
            long deadline = System.nanoTime() + Duration.ofSeconds(12).toNanos();
            var accessCache = new HashMap<AccessPair, RouteAttempt>();
            var locations = points.stream().map(ValhallaTopologyRouting::location).toList();
            // Keep the essential origin-to-destination and reverse legs separate from
            // inter-order traffic. Alternate directions within each group; a slow group
            // cannot use the entire batch deadline. Zero-length legs need no provider call.
            for (int i = 0; i < n; i++) result[i][i] = new Ride(0, 0);
            var essential = new ArrayDeque<MatrixBlock>();
            var optional = new ArrayDeque<MatrixBlock>();
            // Even a wholly coincident matrix must not claim routing is operational
            // without a response from the verified provider.
            if (points.stream().allMatch(points.getFirst()::equals))
                essential.add(new MatrixBlock(0, 1, 0, 1));
            for (int i = 1; i < n; i += MATRIX_BLOCK) {
                int last = Math.min(i + MATRIX_BLOCK, n);
                essential.add(new MatrixBlock(0, 1, i, last));
                essential.add(new MatrixBlock(i, last, 0, 1));
                for (int j = 1; j < n; j += MATRIX_BLOCK)
                    optional.add(new MatrixBlock(i, last, j, Math.min(j + MATRIX_BLOCK, n)));
            }
            boolean complete =
                    fillMatrixBlocks(
                            points,
                            locations,
                            result,
                            accessCache,
                            deadline,
                            essential,
                            branchIndex);
            complete &=
                    fillMatrixBlocks(
                            points,
                            locations,
                            result,
                            accessCache,
                            deadline,
                            optional,
                            branchIndex);
            if (!complete) {
                // A failed block must not discard independently verified legs. Unknown legs
                // remain null and can never be used by the optimizer.
                for (int i = 0; i < n; i++)
                    for (int j = 0; j < n; j++)
                        if (!points.get(i).equals(points.get(j)) && result[i][j] != null)
                            return Optional.of(result);
                return Optional.empty();
            }
            return Optional.of(result);
        } finally {
            MethodTiming.finish(
                    started, ValhallaTopologyRouting.class, "dispatchMatrix(List<Point>,int)");
        }
    }

    /** Identifies one directional access connection for this matrix request. */
    private record AccessPair(Point from, Point to, boolean merchantFrom, boolean merchantTo) {}

    /** Half-open source and destination ranges; splitting never changes matrix indices. */
    private record MatrixBlock(int first, int last, int targetFirst, int targetLast) {}

    /** A split is deferred behind other independent blocks in the same priority phase. */
    private enum MatrixOutcome {
        COMPLETE,
        FAILED,
        SPLIT
    }

    /** Processes independent blocks before retrying their failed subranges. */
    private boolean fillMatrixBlocks(
            List<Point> points,
            List<Map<String, Object>> locations,
            Ride[][] result,
            Map<AccessPair, RouteAttempt> cache,
            long deadline,
            ArrayDeque<MatrixBlock> pending,
            int branchIndex) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class,
                        "fillMatrixBlocks(List<Point>,List<Map<String,Object>>,Ride[][],Map<AccessPair,RouteAttempt>,long,ArrayDeque<MatrixBlock>,int)");
        try {
            boolean complete = true;
            while (!pending.isEmpty()) {
                if (Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline)
                    return false;
                var block = pending.removeFirst();
                var outcome =
                        matrixBlock(points, locations, result, cache, deadline, block, branchIndex);
                if (outcome == MatrixOutcome.FAILED) complete = false;
                else if (outcome == MatrixOutcome.SPLIT) {
                    int sources = block.last() - block.first();
                    int targets = block.targetLast() - block.targetFirst();
                    if (sources > 1 && sources >= targets) {
                        int middle = block.first() + sources / 2;
                        pending.addLast(
                                new MatrixBlock(
                                        block.first(),
                                        middle,
                                        block.targetFirst(),
                                        block.targetLast()));
                        pending.addLast(
                                new MatrixBlock(
                                        middle,
                                        block.last(),
                                        block.targetFirst(),
                                        block.targetLast()));
                    } else if (targets > 1) {
                        int middle = block.targetFirst() + targets / 2;
                        pending.addLast(
                                new MatrixBlock(
                                        block.first(), block.last(), block.targetFirst(), middle));
                        pending.addLast(
                                new MatrixBlock(
                                        block.first(), block.last(), middle, block.targetLast()));
                    } else {
                        complete = false;
                    }
                }
            }
            return complete;
        } finally {
            MethodTiming.finish(
                    started,
                    ValhallaTopologyRouting.class,
                    "fillMatrixBlocks(List<Point>,List<Map<String,Object>>,Ride[][],Map<AccessPair,RouteAttempt>,long,ArrayDeque<MatrixBlock>,int)");
        }
    }

    /** Bounds each matrix request and its access checks; unknown legs are never usable. */
    private MatrixOutcome matrixBlock(
            List<Point> points,
            List<Map<String, Object>> locations,
            Ride[][] result,
            Map<AccessPair, RouteAttempt> accessCache,
            long deadline,
            MatrixBlock block,
            int branchIndex) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class,
                        "matrixBlock(List<Point>,List<Map<String,Object>>,Ride[][],Map<AccessPair,RouteAttempt>,long,MatrixBlock,int)");
        try {
            long blockDeadline = Math.min(deadline, System.nanoTime() + MATRIX_BLOCK_NANOS);
            long remaining = blockDeadline - System.nanoTime();
            if (remaining <= 0) return MatrixOutcome.FAILED;
            int first = block.first(), last = block.last();
            int targetFirst = block.targetFirst(), targetLast = block.targetLast();
            // No request is necessary when every pair is already verified or coincident.
            boolean missing = false;
            for (int i = first; i < last; i++)
                for (int j = targetFirst; j < targetLast; j++) {
                    if (points.get(i).equals(points.get(j))) result[i][j] = new Ride(0, 0);
                    if (result[i][j] == null) missing = true;
                }
            if (!missing && !(first == 0 && last == 1 && targetFirst == 0 && targetLast == 1))
                return MatrixOutcome.COMPLETE;
            var response =
                    requestResult(
                            "/sources_to_targets",
                            Map.of(
                                    "sources",
                                    locations.subList(first, last),
                                    "targets",
                                    locations.subList(targetFirst, targetLast),
                                    "costing",
                                    settings.costing(),
                                    "units",
                                    "kilometers",
                                    "verbose",
                                    true,
                                    "shape_format",
                                    "polyline6"),
                            Duration.ofNanos(Math.min(remaining, MATRIX_REQUEST_NANOS)));
            if (response.data().isEmpty()) {
                if (response.timedOut()) return MatrixOutcome.SPLIT;
                if (!response.unreachable() || (first == 0 && targetFirst == 0))
                    return MatrixOutcome.FAILED;
                return last - first == 1 && targetLast - targetFirst == 1
                        ? MatrixOutcome.COMPLETE
                        : MatrixOutcome.SPLIT;
            }
            JsonNode data = response.data().get();
            if (!"kilometers".equals(data.path("units").asText())) return MatrixOutcome.FAILED;
            JsonNode rows = data.path("sources_to_targets");
            if (!rows.isArray() || rows.size() != last - first) return MatrixOutcome.FAILED;
            for (int i = first; i < last; i++) {
                var row = rows.get(i - first);
                if (!row.isArray() || row.size() != targetLast - targetFirst)
                    return MatrixOutcome.FAILED;
                for (int j = targetFirst; j < targetLast; j++) {
                    if (System.nanoTime() >= blockDeadline) return MatrixOutcome.SPLIT;
                    var cell = row.get(j - targetFirst);
                    if (cell.path("from_index").asInt(-1) != i - first
                            || cell.path("to_index").asInt(-1) != j - targetFirst)
                        return MatrixOutcome.FAILED;
                }
            }
            for (int i = first; i < last; i++) {
                var row = rows.get(i - first);
                for (int j = targetFirst; j < targetLast; j++) {
                    if (result[i][j] != null) continue;
                    if (System.nanoTime() >= blockDeadline) return MatrixOutcome.SPLIT;
                    var cell = row.get(j - targetFirst);
                    result[i][j] =
                            matrixRide(
                                            cell,
                                            points.get(i),
                                            points.get(j),
                                            accessCache,
                                            blockDeadline,
                                            i == branchIndex,
                                            j == branchIndex)
                                    .orElse(null);
                }
            }
            return MatrixOutcome.COMPLETE;
        } finally {
            MethodTiming.finish(
                    started,
                    ValhallaTopologyRouting.class,
                    "matrixBlock(List<Point>,List<Map<String,Object>>,Ride[][],Map<AccessPair,RouteAttempt>,long,MatrixBlock,int)");
        }
    }

    /** Rejects missing, malformed or unverified matrix legs; caches directional access checks. */
    private Optional<Ride> matrixRide(
            JsonNode cell,
            Point from,
            Point to,
            Map<AccessPair, RouteAttempt> cache,
            long deadline,
            boolean merchantFrom,
            boolean merchantTo) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class,
                        "matrixRide(JsonNode,Point,Point,Map<AccessPair,RouteAttempt>,long,boolean,boolean)");
        try {
            if (!cell.path("time").isNumber() || !cell.path("distance").isNumber())
                return Optional.empty();
            double seconds = cell.path("time").asDouble(Double.NaN);
            double metres = cell.path("distance").asDouble(Double.NaN) * 1000;
            if (!Double.isFinite(seconds)
                    || !Double.isFinite(metres)
                    || seconds < 0
                    || metres < 0
                    || seconds > 86400
                    || metres > 1000000) return Optional.empty();
            var shape = endpoints(cell.path("shape").asText(""));
            Point first = shape.isEmpty() ? matrixPoint(cell, "begin") : shape.getFirst();
            Point last = shape.isEmpty() ? matrixPoint(cell, "end") : shape.getLast();
            if (first == null || last == null) return Optional.empty();
            double displacement = distance(first, last);
            // Matrix distances are rounded to 0.001 km; keep the same geometric check as routes.
            if (metres + 2 < displacement || (seconds == 0 && (metres > 2 || displacement > 2)))
                return Optional.empty();
            var departure = matrixAccess(from, first, cache, deadline, merchantFrom, false).ride();
            if (departure.isEmpty()) return Optional.empty();
            var arrival = matrixAccess(last, to, cache, deadline, false, merchantTo).ride();
            if (arrival.isEmpty()) return Optional.empty();
            return Optional.of(
                    new Ride(
                            seconds + departure.get().seconds() + arrival.get().seconds(),
                            metres + departure.get().metres() + arrival.get().metres()));
        } finally {
            MethodTiming.finish(
                    started,
                    ValhallaTopologyRouting.class,
                    "matrixRide(JsonNode,Point,Point,Map<AccessPair,RouteAttempt>,long,boolean,boolean)");
        }
    }

    /** Caches verified or definitively unreachable access, not transient provider failures. */
    private RouteAttempt matrixAccess(
            Point from,
            Point to,
            Map<AccessPair, RouteAttempt> cache,
            long deadline,
            boolean merchantFrom,
            boolean merchantTo) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class,
                        "matrixAccess(Point,Point,Map<AccessPair,RouteAttempt>,long,boolean,boolean)");
        try {
            var key = new AccessPair(from, to, merchantFrom, merchantTo);
            var existing = cache.get(key);
            if (existing != null) return existing;
            var attempt =
                    accessResult(
                            from,
                            to,
                            Math.min(deadline, System.nanoTime() + MATRIX_REQUEST_NANOS),
                            true,
                            merchantFrom,
                            merchantTo);
            if (attempt.ride().isPresent() || attempt.unreachable()) cache.put(key, attempt);
            return attempt;
        } finally {
            MethodTiming.finish(
                    started,
                    ValhallaTopologyRouting.class,
                    "matrixAccess(Point,Point,Map<AccessPair,RouteAttempt>,long,boolean,boolean)");
        }
    }

    /** Reads the actual correlated matrix endpoint, never the echoed input location. */
    private static Point matrixPoint(JsonNode cell, String prefix) {
        long started =
                MethodTiming.start(ValhallaTopologyRouting.class, "matrixPoint(JsonNode,String)");
        try {
            if (!cell.path(prefix + "_lat").isNumber() || !cell.path(prefix + "_lon").isNumber())
                return null;
            double lat = cell.path(prefix + "_lat").asDouble(Double.NaN);
            double lon = cell.path(prefix + "_lon").asDouble(Double.NaN);
            return Double.isFinite(lat)
                            && Double.isFinite(lon)
                            && Math.abs(lat) <= 90
                            && Math.abs(lon) <= 180
                    ? new Point(lat, lon)
                    : null;
        } finally {
            MethodTiming.finish(
                    started, ValhallaTopologyRouting.class, "matrixPoint(JsonNode,String)");
        }
    }

    /** Applies the requested access policy without relaxing branch-to-branch routing. */
    private RouteAttempt routeWithAccess(Point from, Point to, boolean retryAccess) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class, "routeWithAccess(Point,Point,boolean)");
        try {
            long deadline = System.nanoTime() + Duration.ofSeconds(4).toNanos();
            var data =
                    requestResult(
                            "/route",
                            Map.of(
                                    "locations",
                                    List.of(location(from), location(to)),
                                    "costing",
                                    settings.costing(),
                                    "units",
                                    "kilometers"),
                            Duration.ofNanos(Math.max(1, deadline - System.nanoTime())));
            // A two-location routing error does not identify the failed endpoint. Until the
            // branch has been verified, do not blame the customer or ask them to move their pin.
            if (data.data().isEmpty()) return new RouteAttempt(Optional.empty(), false);
            var parsed = parseRoute(data.data().get().path("trip"));
            if (parsed.isEmpty()) return new RouteAttempt(Optional.empty(), false);
            var route = parsed.get();
            var start =
                    accessResult(
                            from,
                            route.first(),
                            deadline,
                            retryAccess,
                            retryAccess && settings.verified(),
                            false);
            // A failure at the branch is an operational problem, not a customer pin problem.
            if (start.ride().isEmpty()) {
                // Avoid logging customer coordinates or emitting one warning per retry.
                long now = System.currentTimeMillis();
                long next = nextMerchantWarning.get();
                if (retryAccess
                        && now >= next
                        && nextMerchantWarning.compareAndSet(next, now + 60_000))
                    LOG.warn(
                            "Delivery merchant access check failed: {}",
                            start.unreachable()
                                    ? "mapped entrance outside access limits"
                                    : "routing response unavailable");
                return new RouteAttempt(Optional.empty(), false);
            }
            var end = accessResult(route.last(), to, deadline, retryAccess, false, false);
            if (end.ride().isEmpty()) return end;
            return new RouteAttempt(
                    Optional.of(
                            new Ride(
                                    route.ride().seconds()
                                            + start.ride().get().seconds()
                                            + end.ride().get().seconds(),
                                    route.ride().metres()
                                            + start.ride().get().metres()
                                            + end.ride().get().metres())),
                    false);
        } finally {
            MethodTiming.finish(
                    started, ValhallaTopologyRouting.class, "routeWithAccess(Point,Point,boolean)");
        }
    }

    /** Uses the same bounded correlation settings for every vehicle location. */
    private static Map<String, Object> location(Point point) {
        long started = MethodTiming.start(ValhallaTopologyRouting.class, "location(Point)");
        try {
            return Map.of(
                    "lat",
                    point.latitude(),
                    "lon",
                    point.longitude(),
                    "radius",
                    MAX_ACCESS_METRES,
                    "search_cutoff",
                    MAX_ACCESS_METRES);
        } finally {
            MethodTiming.finish(started, ValhallaTopologyRouting.class, "location(Point)");
        }
    }

    /** A measured route and the actual road coordinates returned by Valhalla. */
    private record RouteShape(Ride ride, Point first, Point last) {}

    /** Rejects malformed route summaries and missing endpoint geometry. */
    private static Optional<RouteShape> parseRoute(JsonNode trip) {
        long started = MethodTiming.start(ValhallaTopologyRouting.class, "parseRoute(JsonNode)");
        try {
            var total = trip.path("summary");
            double seconds = total.path("time").asDouble(Double.NaN);
            double metres = total.path("length").asDouble(Double.NaN) * 1000;
            var legs = trip.path("legs");
            if (!Double.isFinite(seconds)
                    || !Double.isFinite(metres)
                    || seconds < 0
                    || metres < 0
                    || !legs.isArray()
                    || legs.size() != 1) return Optional.empty();
            var ends = endpoints(legs.get(0).path("shape").asText(""));
            if (ends.isEmpty()) return Optional.empty();
            double displacement = distance(ends.getFirst(), ends.getLast());
            // Provider summary rounding may lose a metre; a nontrivial route cannot
            // have zero duration or be shorter than the straight-line displacement.
            if (metres + 2 < displacement || (seconds == 0 && (metres > 2 || displacement > 2)))
                return Optional.empty();
            return Optional.of(
                    new RouteShape(new Ride(seconds, metres), ends.getFirst(), ends.getLast()));
        } finally {
            MethodTiming.finish(started, ValhallaTopologyRouting.class, "parseRoute(JsonNode)");
        }
    }

    /** Requires a measured pedestrian connection for meaningful off-road endpoint gaps. */
    static Optional<Ride> verifiedRide(
            JsonNode trip,
            Point from,
            Point to,
            BiFunction<Point, Point, Optional<Ride>> pedestrian) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class,
                        "verifiedRide(JsonNode,Point,Point,BiFunction<Point,Point,Optional<Ride>>)");
        try {
            return verifiedRide(trip, from, to, pedestrian, pedestrian);
        } finally {
            MethodTiming.finish(
                    started,
                    ValhallaTopologyRouting.class,
                    "verifiedRide(JsonNode,Point,Point,BiFunction<Point,Point,Optional<Ride>>)");
        }
    }

    /** Verifies the two access legs independently using their respective access policies. */
    static Optional<Ride> verifiedRide(
            JsonNode trip,
            Point from,
            Point to,
            BiFunction<Point, Point, Optional<Ride>> departureAccess,
            BiFunction<Point, Point, Optional<Ride>> arrivalAccess) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class,
                        "verifiedRide(JsonNode,Point,Point,BiFunction<Point,Point,Optional<Ride>>,BiFunction<Point,Point,Optional<Ride>>)");
        try {
            var parsed = parseRoute(trip);
            if (parsed.isEmpty()) return Optional.empty();
            var route = parsed.get();
            var start = accessLeg(from, route.first(), departureAccess);
            if (start.isEmpty()) return Optional.empty();
            var end = accessLeg(route.last(), to, arrivalAccess);
            if (end.isEmpty()) return Optional.empty();
            return Optional.of(
                    new Ride(
                            route.ride().seconds() + start.get().seconds() + end.get().seconds(),
                            route.ride().metres() + start.get().metres() + end.get().metres()));
        } finally {
            MethodTiming.finish(
                    started,
                    ValhallaTopologyRouting.class,
                    "verifiedRide(JsonNode,Point,Point,BiFunction<Point,Point,Optional<Ride>>,BiFunction<Point,Point,Optional<Ride>>)");
        }
    }

    /** Allows only entrance-scale uncertainty without a mapped pedestrian connection. */
    private static Optional<Ride> accessLeg(
            Point from, Point to, BiFunction<Point, Point, Optional<Ride>> pedestrian) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class,
                        "accessLeg(Point,Point,BiFunction<Point,Point,Optional<Ride>>)");
        try {
            double gap = distance(from, to);
            if (gap > MAX_ACCESS_METRES) return Optional.empty();
            if (gap <= ENTRANCE_METRES) return Optional.of(new Ride(Math.ceil(gap), gap));
            return pedestrian
                    .apply(from, to)
                    .filter(
                            ride ->
                                    Double.isFinite(ride.seconds())
                                            && Double.isFinite(ride.metres())
                                            && ride.seconds() > 0
                                            && ride.seconds() <= 300
                                            && ride.metres() >= gap - 2
                                            && ride.metres() <= 300);
        } finally {
            MethodTiming.finish(
                    started,
                    ValhallaTopologyRouting.class,
                    "accessLeg(Point,Point,BiFunction<Point,Point,Optional<Ride>>)");
        }
    }

    /** Applies the same bounded access validation to classified routing outcomes. */
    private RouteAttempt accessResult(
            Point from,
            Point to,
            long deadline,
            boolean retryAccess,
            boolean merchantFrom,
            boolean merchantTo) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class,
                        "accessResult(Point,Point,long,boolean,boolean,boolean)");
        try {
            double gap = distance(from, to);
            if (!Double.isFinite(gap)) return new RouteAttempt(Optional.empty(), false);
            if (gap > MAX_ACCESS_METRES) return new RouteAttempt(Optional.empty(), true);
            if (gap <= ENTRANCE_METRES)
                return new RouteAttempt(Optional.of(new Ride(Math.ceil(gap), gap)), false);
            var attempt = pedestrianRide(from, to, deadline, ENTRANCE_METRES);
            if (retryAccess && attempt.missingEdges()) {
                // A wider candidate search may find a mapped entrance. It must still return
                // geometry within bounded endpoint tolerances; only the verified merchant may have
                // a larger residual.
                attempt = pedestrianRide(from, to, deadline, RETRY_SEARCH_METRES);
            }
            if (attempt.data().isEmpty())
                return new RouteAttempt(Optional.empty(), attempt.unreachable());
            var parsed = parseRoute(attempt.data().get().path("trip"));
            if (parsed.isEmpty()) return new RouteAttempt(Optional.empty(), false);
            var route = parsed.get();
            double start = distance(from, route.first());
            double end = distance(to, route.last());
            if (start > (merchantFrom ? MERCHANT_ENTRANCE_METRES : ENTRANCE_METRES)
                    || end > (merchantTo ? MERCHANT_ENTRANCE_METRES : ENTRANCE_METRES))
                return new RouteAttempt(Optional.empty(), true);
            var measured =
                    new Ride(
                            route.ride().seconds()
                                    + Math.ceil(start + end)
                                    + (start > ENTRANCE_METRES || end > ENTRANCE_METRES
                                            ? MERCHANT_ACCESS_BUFFER_SECONDS
                                            : 0),
                            route.ride().metres() + start + end);
            var verified = accessLeg(from, to, (a, b) -> Optional.of(measured));
            return new RouteAttempt(verified, verified.isEmpty());
        } finally {
            MethodTiming.finish(
                    started,
                    ValhallaTopologyRouting.class,
                    "accessResult(Point,Point,long,boolean,boolean,boolean)");
        }
    }

    /** Queries a pedestrian connection with the original pin and a shared deadline. */
    private RoutingResponse pedestrianRide(Point from, Point to, long deadline, int searchRadius) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class, "pedestrianRide(Point,Point,long,int)");
        try {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return new RoutingResponse(Optional.empty(), false, false, false);
            return requestResult(
                    "/route",
                    Map.of(
                            "locations",
                            List.of(
                                    Map.of(
                                            "lat",
                                            from.latitude(),
                                            "lon",
                                            from.longitude(),
                                            "radius",
                                            searchRadius,
                                            "search_cutoff",
                                            searchRadius,
                                            "minimum_reachability",
                                            1),
                                    Map.of(
                                            "lat",
                                            to.latitude(),
                                            "lon",
                                            to.longitude(),
                                            "radius",
                                            searchRadius,
                                            "search_cutoff",
                                            searchRadius,
                                            "minimum_reachability",
                                            1)),
                            "costing",
                            "pedestrian",
                            "units",
                            "kilometers"),
                    Duration.ofNanos(remaining));
        } finally {
            MethodTiming.finish(
                    started, ValhallaTopologyRouting.class, "pedestrianRide(Point,Point,long,int)");
        }
    }

    /**
     * Decodes Valhalla's default six-decimal polyline, rejecting incomplete/invalid coordinates.
     */
    private static List<Point> endpoints(String shape) {
        long started = MethodTiming.start(ValhallaTopologyRouting.class, "endpoints(String)");
        try {
            long[] coordinates = {0, 0};
            Point first = null;
            Point last = null;
            int index = 0;
            while (index < shape.length()) {
                for (int axis = 0; axis < 2; axis++) {
                    long value = 0;
                    int shift = 0;
                    int chunk;
                    do {
                        if (index >= shape.length() || shift > 30) return List.of();
                        chunk = shape.charAt(index++) - 63;
                        if (chunk < 0 || chunk > 63) return List.of();
                        value |= (long) (chunk & 31) << shift;
                        shift += 5;
                    } while (chunk >= 32);
                    coordinates[axis] += (value & 1) == 0 ? value >> 1 : ~(value >> 1);
                }
                if (Math.abs(coordinates[0]) > 90_000_000L
                        || Math.abs(coordinates[1]) > 180_000_000L) return List.of();
                last = new Point(coordinates[0] / 1_000_000.0, coordinates[1] / 1_000_000.0);
                if (first == null) first = last;
            }
            return first == null ? List.of() : List.of(first, last);
        } finally {
            MethodTiming.finish(started, ValhallaTopologyRouting.class, "endpoints(String)");
        }
    }

    /** Computes great-circle distance in metres for endpoint validation. */
    private static double distance(Point a, Point b) {
        long started = MethodTiming.start(ValhallaTopologyRouting.class, "distance(Point,Point)");
        try {
            double phi = Math.toRadians(b.latitude() - a.latitude());
            double lambda = Math.toRadians(b.longitude() - a.longitude());
            double h =
                    Math.pow(Math.sin(phi / 2), 2)
                            + Math.cos(Math.toRadians(a.latitude()))
                                    * Math.cos(Math.toRadians(b.latitude()))
                                    * Math.pow(Math.sin(lambda / 2), 2);
            return 12_742_000 * Math.asin(Math.sqrt(Math.max(0, Math.min(1, h))));
        } finally {
            MethodTiming.finish(started, ValhallaTopologyRouting.class, "distance(Point,Point)");
        }
    }

    /** Uses a fixed server URL, bounded timeout, no redirects and no request-coordinate logging. */
    private Optional<JsonNode> request(String path, Map<String, Object> payload) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class, "request(String,Map<String,Object>)");
        try {
            return request(path, payload, Duration.ofSeconds(4));
        } finally {
            MethodTiming.finish(
                    started, ValhallaTopologyRouting.class, "request(String,Map<String,Object>)");
        }
    }

    /** Shares a bounded routing deadline with subsequent pedestrian access checks. */
    private Optional<JsonNode> request(String path, Map<String, Object> payload, Duration timeout) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class,
                        "request(String,Map<String,Object>,Duration)");
        try {
            return requestResult(path, payload, timeout).data();
        } finally {
            MethodTiming.finish(
                    started,
                    ValhallaTopologyRouting.class,
                    "request(String,Map<String,Object>,Duration)");
        }
    }

    /** Parsed provider response or a classified missing-edge result. */
    private record RoutingResponse(
            Optional<JsonNode> data, boolean missingEdges, boolean unreachable, boolean timedOut) {}

    /** Sends a bounded provider request and distinguishes missing mapped edges from failure. */
    private RoutingResponse requestResult(
            String path, Map<String, Object> payload, Duration timeout) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class,
                        "requestResult(String,Map<String,Object>,Duration)");
        try {
            try {
                if (settings.routingUrl().isBlank())
                    return new RoutingResponse(Optional.empty(), false, false, false);
                var uri = URI.create(settings.routingUrl().replaceAll("/+$", "") + path);
                var message =
                        HttpRequest.newBuilder(uri)
                                .timeout(timeout)
                                .header("Content-Type", "application/json")
                                .POST(
                                        HttpRequest.BodyPublishers.ofByteArray(
                                                mapper.writeValueAsBytes(payload)))
                                .build();
                // Bound the full exchange, including a response body stalled after headers.
                var exchange = http.sendAsync(message, HttpResponse.BodyHandlers.ofByteArray());
                HttpResponse<byte[]> response;
                try {
                    response = exchange.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
                } finally {
                    if (!exchange.isDone()) exchange.cancel(true);
                }
                if (response.body().length > 2_000_000)
                    return new RoutingResponse(Optional.empty(), false, false, false);
                if (response.statusCode() != 200) {
                    if (response.statusCode() == 400) {
                        var failure = mapper.readTree(response.body());
                        String error = failure.path("error").asText();
                        int code = failure.path("error_code").asInt(-1);
                        boolean missing = "No suitable edges near location".equals(error);
                        boolean disconnected = "No path could be found for input".equals(error);
                        return new RoutingResponse(
                                Optional.empty(),
                                missing,
                                missing
                                        || disconnected
                                        || ("/sources_to_targets".equals(path)
                                                && (code == 154
                                                        || code == 170
                                                        || code == 171
                                                        || code == 442)),
                                false);
                    }
                    return new RoutingResponse(Optional.empty(), false, false, false);
                }
                return new RoutingResponse(
                        Optional.of(mapper.readTree(response.body())), false, false, false);
            } catch (TimeoutException timedOut) {
                return new RoutingResponse(Optional.empty(), false, false, true);
            } catch (ExecutionException failed) {
                return new RoutingResponse(
                        Optional.empty(),
                        false,
                        false,
                        failed.getCause() instanceof HttpTimeoutException);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return new RoutingResponse(Optional.empty(), false, false, false);
            } catch (Exception unavailable) {
                return new RoutingResponse(Optional.empty(), false, false, false);
            }
        } finally {
            MethodTiming.finish(
                    started,
                    ValhallaTopologyRouting.class,
                    "requestResult(String,Map<String,Object>,Duration)");
        }
    }
}
