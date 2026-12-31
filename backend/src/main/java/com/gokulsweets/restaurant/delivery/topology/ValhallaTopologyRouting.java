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

/** Uses outbound two-wheeler routes. Both pair directions are measured by the caller. */
@Component
public class ValhallaTopologyRouting implements TopologyRouting {
    static final int MAX_ACCESS_METRES = 100;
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
            var data =
                    request(
                            "/route",
                            Map.of(
                                    "locations",
                                    List.of(location(from), location(to)),
                                    "costing",
                                    settings.costing(),
                                    "units",
                                    "kilometers"));
            if (data.isEmpty()) return Optional.empty();
            return verifiedRide(data.get().path("trip"), from, to);
        } finally {
            MethodTiming.finish(started, ValhallaTopologyRouting.class, "route(Point,Point)");
        }
    }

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

    /** Independently checks actual snapped endpoints and includes estimated last-metre access. */
    static Optional<Ride> verifiedRide(JsonNode trip, Point from, Point to) {
        long started =
                MethodTiming.start(
                        ValhallaTopologyRouting.class, "verifiedRide(JsonNode,Point,Point)");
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
            var endpoints = endpoints(legs.get(0).path("shape").asText(""));
            if (endpoints.isEmpty()) return Optional.empty();
            double startGap = distance(from, endpoints.getFirst());
            double endGap = distance(to, endpoints.getLast());
            if (startGap > MAX_ACCESS_METRES || endGap > MAX_ACCESS_METRES) return Optional.empty();
            double access = startGap + endGap;
            // Conservative access allowance at one metre per second; keep the original pin.
            return Optional.of(new Ride(seconds + Math.ceil(access), metres + access));
        } finally {
            MethodTiming.finish(
                    started, ValhallaTopologyRouting.class, "verifiedRide(JsonNode,Point,Point)");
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
            try {
                if (settings.routingUrl().isBlank()) return Optional.empty();
                var uri = URI.create(settings.routingUrl().replaceAll("/+$", "") + path);
                var message =
                        HttpRequest.newBuilder(uri)
                                .timeout(Duration.ofSeconds(4))
                                .header("Content-Type", "application/json")
                                .POST(
                                        HttpRequest.BodyPublishers.ofByteArray(
                                                mapper.writeValueAsBytes(payload)))
                                .build();
                var response = http.send(message, HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() != 200 || response.body().length > 2_000_000)
                    return Optional.empty();
                return Optional.of(mapper.readTree(response.body()));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return Optional.empty();
            } catch (Exception unavailable) {
                return Optional.empty();
            }
        } finally {
            MethodTiming.finish(
                    started, ValhallaTopologyRouting.class, "request(String,Map<String,Object>)");
        }
    }
}
