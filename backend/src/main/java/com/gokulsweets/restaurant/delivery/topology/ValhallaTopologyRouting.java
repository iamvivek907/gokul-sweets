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

    /** Retries customer access correlation without accepting an unverified walking connection. */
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

    /** Applies the requested access policy without relaxing branch-to-branch routing. */
    private RouteAttempt routeWithAccess(Point from, Point to, boolean retryDestination) {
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
            var start = accessResult(from, route.first(), deadline, false);
            // A failure at the branch is an operational problem, not a customer pin problem.
            if (start.ride().isEmpty()) return new RouteAttempt(Optional.empty(), false);
            var end = accessResult(route.last(), to, deadline, retryDestination);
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
            Point from, Point to, long deadline, boolean retryDestination) {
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
            if (retryDestination && attempt.missingEdges()) {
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
    private RoutingResponse pedestrianRide(
            Point from, Point to, long deadline, int destinationSearch) {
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
                                            ENTRANCE_METRES,
                                            "search_cutoff",
                                            ENTRANCE_METRES),
                                    Map.of(
                                            "lat",
                                            to.latitude(),
                                            "lon",
                                            to.longitude(),
                                            "radius",
                                            destinationSearch,
                                            "search_cutoff",
                                            destinationSearch)),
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
                        String error = mapper.readTree(response.body()).path("error").asText();
                        boolean missing = "No suitable edges near location".equals(error);
                        boolean disconnected = "No path could be found for input".equals(error);
                        return new RoutingResponse(
                                Optional.empty(), missing, missing || disconnected);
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
