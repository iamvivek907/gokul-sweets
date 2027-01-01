package com.gokulsweets.restaurant.delivery.topology;

import com.gokulsweets.restaurant.observability.MethodTiming;

import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;

/** Uses outbound two-wheeler routes. Both pair directions are measured by the caller. */
@Component
public class ValhallaTopologyRouting implements TopologyRouting {
    static final int MAX_ACCESS_METRES = 100;
    private static final int MATRIX_BLOCK = 12;
    private static final int MAX_MATRIX_POINTS = 100;
    private static final int ENTRANCE_METRES = 10;
    private static final int RETRY_SEARCH_METRES = 50;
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
    public Optional<Ride[][]> dispatchMatrix(List<Point> points) {
        long started =
                MethodTiming.start(ValhallaTopologyRouting.class, "dispatchMatrix(List<Point>)");
        try {
            if (!settings.ready()
                    || !settings.verified()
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
            boolean complete = true;
            // Branch-connected legs are essential for any trip. Give them priority
            // over optional inter-order legs when the shared request budget is exhausted.
            for (int phase = 0; phase < 2; phase++) {
                for (int i = 0; i < n; i += MATRIX_BLOCK) {
                    for (int j = 0; j < n; j += MATRIX_BLOCK) {
                        if ((phase == 0) != (i == 0 || j == 0)) continue;
                        complete &=
                                matrixBlock(
                                        points,
                                        locations,
                                        result,
                                        accessCache,
                                        deadline,
                                        i,
                                        Math.min(i + MATRIX_BLOCK, n),
                                        j,
                                        Math.min(j + MATRIX_BLOCK, n));
                    }
                }
            }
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
                    started, ValhallaTopologyRouting.class, "dispatchMatrix(List<Point>)");
        }
    }

    /** Identifies one directional access connection for this matrix request. */
    private record AccessPair(Point from, Point to) {}

    /** Isolate an uncorrelatable rider/pin instead of rejecting all other feasible riders. */
    private boolean matrixBlock(
            List<Point> points,
            List<Map<String, Object>> locations,
            Ride[][] result,
            Map<AccessPair, RouteAttempt> accessCache,
            long deadline,
            int first,
            int last,
            int targetFirst,
            int targetLast) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class,
                        "matrixBlock(List<Point>,List<Map<String,Object>>,Ride[][],Map<AccessPair,RouteAttempt>,long,int,int,int,int)");
        try {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return false;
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
                            Duration.ofNanos(remaining));
            if (response.data().isEmpty()) {
                if (!response.unreachable()) return false;
                if (last - first > 1 && last - first >= targetLast - targetFirst) {
                    int middle = first + (last - first) / 2;
                    boolean firstHalf =
                            matrixBlock(
                                    points,
                                    locations,
                                    result,
                                    accessCache,
                                    deadline,
                                    first,
                                    middle,
                                    targetFirst,
                                    targetLast);
                    boolean secondHalf =
                            matrixBlock(
                                    points,
                                    locations,
                                    result,
                                    accessCache,
                                    deadline,
                                    middle,
                                    last,
                                    targetFirst,
                                    targetLast);
                    return firstHalf && secondHalf;
                }
                if (targetLast - targetFirst > 1) {
                    int middle = targetFirst + (targetLast - targetFirst) / 2;
                    boolean firstHalf =
                            matrixBlock(
                                    points,
                                    locations,
                                    result,
                                    accessCache,
                                    deadline,
                                    first,
                                    last,
                                    targetFirst,
                                    middle);
                    boolean secondHalf =
                            matrixBlock(
                                    points,
                                    locations,
                                    result,
                                    accessCache,
                                    deadline,
                                    first,
                                    last,
                                    middle,
                                    targetLast);
                    return firstHalf && secondHalf;
                }
                if (points.get(first).equals(points.get(targetFirst)))
                    result[first][targetFirst] = new Ride(0, 0);
                return true;
            }
            JsonNode data = response.data().get();
            if (!"kilometers".equals(data.path("units").asText())) return false;
            JsonNode rows = data.path("sources_to_targets");
            if (!rows.isArray() || rows.size() != last - first) return false;
            for (int i = first; i < last; i++) {
                var row = rows.get(i - first);
                if (!row.isArray() || row.size() != targetLast - targetFirst) return false;
                for (int j = targetFirst; j < targetLast; j++) {
                    if (System.nanoTime() >= deadline) return false;
                    var cell = row.get(j - targetFirst);
                    if (cell.path("from_index").asInt(-1) != i - first
                            || cell.path("to_index").asInt(-1) != j - targetFirst) return false;
                }
            }
            for (int i = first; i < last; i++) {
                var row = rows.get(i - first);
                for (int j = targetFirst; j < targetLast; j++) {
                    if (System.nanoTime() >= deadline) return false;
                    var cell = row.get(j - targetFirst);
                    if (points.get(i).equals(points.get(j))) {
                        result[i][j] = new Ride(0, 0);
                        continue;
                    }
                    result[i][j] =
                            matrixRide(cell, points.get(i), points.get(j), accessCache, deadline)
                                    .orElse(null);
                }
            }
            return true;
        } finally {
            MethodTiming.finish(
                    started,
                    ValhallaTopologyRouting.class,
                    "matrixBlock(List<Point>,List<Map<String,Object>>,Ride[][],Map<AccessPair,RouteAttempt>,long,int,int,int,int)");
        }
    }

    /** Rejects missing, malformed or unverified matrix legs; caches directional access checks. */
    private Optional<Ride> matrixRide(
            JsonNode cell,
            Point from,
            Point to,
            Map<AccessPair, RouteAttempt> cache,
            long deadline) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class,
                        "matrixRide(JsonNode,Point,Point,Map<AccessPair,RouteAttempt>,long)");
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
            var departure =
                    cache.computeIfAbsent(
                                    new AccessPair(from, first),
                                    key -> accessResult(key.from(), key.to(), deadline, true))
                            .ride();
            if (departure.isEmpty()) return Optional.empty();
            var arrival =
                    cache.computeIfAbsent(
                                    new AccessPair(last, to),
                                    key -> accessResult(key.from(), key.to(), deadline, true))
                            .ride();
            if (arrival.isEmpty()) return Optional.empty();
            return Optional.of(
                    new Ride(
                            seconds + departure.get().seconds() + arrival.get().seconds(),
                            metres + departure.get().metres() + arrival.get().metres()));
        } finally {
            MethodTiming.finish(
                    started,
                    ValhallaTopologyRouting.class,
                    "matrixRide(JsonNode,Point,Point,Map<AccessPair,RouteAttempt>,long)");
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
            var start = accessResult(from, route.first(), deadline, retryAccess);
            // A failure at the branch is an operational problem, not a customer pin problem.
            if (start.ride().isEmpty()) return new RouteAttempt(Optional.empty(), false);
            var end = accessResult(route.last(), to, deadline, retryAccess);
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
    private RouteAttempt accessResult(Point from, Point to, long deadline, boolean retryAccess) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class, "accessResult(Point,Point,long,boolean)");
        try {
            double gap = distance(from, to);
            if (!Double.isFinite(gap)) return new RouteAttempt(Optional.empty(), false);
            if (gap > MAX_ACCESS_METRES) return new RouteAttempt(Optional.empty(), true);
            if (gap <= ENTRANCE_METRES)
                return new RouteAttempt(Optional.of(new Ride(Math.ceil(gap), gap)), false);
            var attempt = pedestrianRide(from, to, deadline, ENTRANCE_METRES);
            if (retryAccess && attempt.missingEdges()) {
                // A wider candidate search may find a mapped entrance. It must still return
                // geometry within the original entrance tolerance at both endpoints.
                attempt = pedestrianRide(from, to, deadline, RETRY_SEARCH_METRES);
            }
            if (attempt.data().isEmpty())
                return new RouteAttempt(Optional.empty(), attempt.unreachable());
            var parsed = parseRoute(attempt.data().get().path("trip"));
            if (parsed.isEmpty()) return new RouteAttempt(Optional.empty(), false);
            var route = parsed.get();
            double start = distance(from, route.first());
            double end = distance(to, route.last());
            if (start > ENTRANCE_METRES || end > ENTRANCE_METRES)
                return new RouteAttempt(Optional.empty(), true);
            var measured =
                    new Ride(
                            route.ride().seconds() + Math.ceil(start + end),
                            route.ride().metres() + start + end);
            var verified = accessLeg(from, to, (a, b) -> Optional.of(measured));
            return new RouteAttempt(verified, verified.isEmpty());
        } finally {
            MethodTiming.finish(
                    started,
                    ValhallaTopologyRouting.class,
                    "accessResult(Point,Point,long,boolean)");
        }
    }

    /** Queries a pedestrian connection with the original pin and a shared deadline. */
    private RoutingResponse pedestrianRide(Point from, Point to, long deadline, int searchRadius) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class, "pedestrianRide(Point,Point,long,int)");
        try {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) return new RoutingResponse(Optional.empty(), false, false);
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
            Optional<JsonNode> data, boolean missingEdges, boolean unreachable) {}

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
                    return new RoutingResponse(Optional.empty(), false, false);
                var uri = URI.create(settings.routingUrl().replaceAll("/+$", "") + path);
                var message =
                        HttpRequest.newBuilder(uri)
                                .timeout(timeout)
                                .header("Content-Type", "application/json")
                                .POST(
                                        HttpRequest.BodyPublishers.ofByteArray(
                                                mapper.writeValueAsBytes(payload)))
                                .build();
                var response = http.send(message, HttpResponse.BodyHandlers.ofByteArray());
                if (response.body().length > 2_000_000)
                    return new RoutingResponse(Optional.empty(), false, false);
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
                                                        || code == 442)));
                    }
                    return new RoutingResponse(Optional.empty(), false, false);
                }
                return new RoutingResponse(
                        Optional.of(mapper.readTree(response.body())), false, false);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return new RoutingResponse(Optional.empty(), false, false);
            } catch (Exception unavailable) {
                return new RoutingResponse(Optional.empty(), false, false);
            }
        } finally {
            MethodTiming.finish(
                    started,
                    ValhallaTopologyRouting.class,
                    "requestResult(String,Map<String,Object>,Duration)");
        }
    }
}
