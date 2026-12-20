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
                                            List.of(
                                                    Map.of(
                                                            "lat",
                                                            origin.latitude(),
                                                            "lon",
                                                            origin.longitude())),
                                    "costing", settings.costing(),
                                    "polygons", true,
                                    "denoise", 0,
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
                                    List.of(
                                            Map.of("lat", from.latitude(), "lon", from.longitude()),
                                            Map.of("lat", to.latitude(), "lon", to.longitude())),
                                    "costing",
                                    settings.costing(),
                                    "units",
                                    "kilometers"));
            if (data.isEmpty()) return Optional.empty();
            var total = data.get().path("trip").path("summary");
            double seconds = total.path("time").asDouble(Double.NaN);
            double metres = total.path("length").asDouble(Double.NaN) * 1000;
            if (!Double.isFinite(seconds) || !Double.isFinite(metres) || seconds < 0 || metres < 0)
                return Optional.empty();
            return Optional.of(new Ride(seconds, metres));
        } finally {
            MethodTiming.finish(started, ValhallaTopologyRouting.class, "route(Point,Point)");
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
