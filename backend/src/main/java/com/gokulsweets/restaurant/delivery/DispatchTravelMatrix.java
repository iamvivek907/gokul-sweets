package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.delivery.topology.TopologyRouting;
import com.gokulsweets.restaurant.delivery.topology.ValhallaTopologyRouting;
import com.gokulsweets.restaurant.delivery.topology.ZoneLookupService;
import com.gokulsweets.restaurant.observability.MethodTiming;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;

/** Builds a directional driving matrix from the configured private routing service. */
@Component
public class DispatchTravelMatrix {
    @Value("${gokul.delivery.trips.routing-url:}")
    private String routingUrl;

    @Value("${gokul.delivery.trips.allow-estimates:false}")
    private boolean allowEstimates;

    private final ValhallaTopologyRouting valhalla;
    private final ZoneLookupService topology;

    public DispatchTravelMatrix(ValhallaTopologyRouting valhalla, ZoneLookupService topology) {
        this.valhalla = valhalla;
        this.topology = topology;
    }

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient client =
            HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(2))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();

    /** Validated map coordinate. */
    public record Point(double latitude, double longitude) {}

    /** Identifies whether the matrix is road-based or a conservative estimate. */
    public record Result(TripOptimizer.Matrix matrix, boolean roadBased, boolean canOffer) {}

    /** Attempts configured road routing, falling back to explicitly labelled estimates. */
    public Result compute(List<Point> points, long branchId) {
        final long started =
                MethodTiming.start(DispatchTravelMatrix.class, "compute(List<Point>,long)");
        try {
            int n = points.size();
            boolean roadPilot = topology.pilot(branchId);
            if (!roadPilot && !routingUrl.isBlank()) {
                try {
                    String coordinates =
                            points.stream()
                                    .map(p -> p.longitude() + "," + p.latitude())
                                    .collect(Collectors.joining(";"));
                    URI uri =
                            URI.create(
                                    routingUrl.replaceAll("/+$", "")
                                            + "/table/v1/driving/"
                                            + coordinates
                                            + "?annotations=duration,distance");
                    var response =
                            client.send(
                                    HttpRequest.newBuilder(uri)
                                            .timeout(Duration.ofSeconds(4))
                                            .GET()
                                            .build(),
                                    HttpResponse.BodyHandlers.ofString());
                    if (response.statusCode() == 200) {
                        var data = json.readTree(response.body());
                        var durations = data.path("durations");
                        var distances = data.path("distances");
                        if (durations.size() == n && distances.size() == n) {
                            long[][] seconds = new long[n][n], metres = new long[n][n];
                            for (int i = 0; i < n; i++) {
                                if (durations.get(i).size() != n || distances.get(i).size() != n)
                                    throw new IllegalStateException("Incomplete matrix");
                                for (int j = 0; j < n; j++) {
                                    var t = durations.get(i).get(j);
                                    var d = distances.get(i).get(j);
                                    if (t.isNull()
                                            || d.isNull()
                                            || !t.isNumber()
                                            || !d.isNumber()) {
                                        seconds[i][j] = -1;
                                        metres[i][j] = -1;
                                    } else {
                                        seconds[i][j] = (long) Math.ceil(t.asDouble() * 1.25);
                                        metres[i][j] = (long) Math.ceil(d.asDouble());
                                    }
                                }
                            }
                            return new Result(
                                    new TripOptimizer.Matrix(seconds, metres), true, true);
                        }
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (Exception unavailable) {
                    /* Provider input and credentials are excluded from logs. */
                }
            } else {
                var routed =
                        valhalla.dispatchMatrix(
                                points.stream()
                                        .map(
                                                p ->
                                                        new TopologyRouting.Point(
                                                                p.latitude(), p.longitude()))
                                        .toList());
                if (routed.isPresent()) {
                    long[][] seconds = new long[n][n], metres = new long[n][n];
                    for (int i = 0; i < n; i++)
                        for (int j = 0; j < n; j++) {
                            var ride = routed.get()[i][j];
                            seconds[i][j] =
                                    ride == null ? -1 : (long) Math.ceil(ride.seconds() * 1.25);
                            metres[i][j] = ride == null ? -1 : (long) Math.ceil(ride.metres());
                        }
                    return new Result(new TripOptimizer.Matrix(seconds, metres), true, true);
                }
            }
            long[][] seconds = new long[n][n], metres = new long[n][n];
            for (int i = 0; i < n; i++)
                for (int j = 0; j < n; j++) {
                    metres[i][j] =
                            i == j
                                    ? 0
                                    : (long)
                                            Math.ceil(distance(points.get(i), points.get(j)) * 1.6);
                    seconds[i][j] =
                            i == j ? 0 : (long) Math.ceil(metres[i][j] / (15000d / 3600)) + 60;
                }
            return new Result(
                    new TripOptimizer.Matrix(seconds, metres), false, !roadPilot && allowEstimates);
        } finally {
            MethodTiming.finish(started, DispatchTravelMatrix.class, "compute(List<Point>,long)");
        }
    }

    /** Computes great-circle metres for bounded fallback only. */
    private double distance(Point a, Point b) {
        final long started =
                MethodTiming.start(DispatchTravelMatrix.class, "distance(Point,Point)");
        try {
            double p1 = Math.toRadians(a.latitude()), p2 = Math.toRadians(b.latitude());
            double dp = p2 - p1, dl = Math.toRadians(b.longitude() - a.longitude());
            double h =
                    Math.sin(dp / 2) * Math.sin(dp / 2)
                            + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
            return 6371000 * 2 * Math.asin(Math.sqrt(Math.min(1, h)));
        } finally {
            MethodTiming.finish(started, DispatchTravelMatrix.class, "distance(Point,Point)");
        }
    }
}
