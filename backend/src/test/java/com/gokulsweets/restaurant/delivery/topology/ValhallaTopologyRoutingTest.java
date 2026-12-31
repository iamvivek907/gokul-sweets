package com.gokulsweets.restaurant.delivery.topology;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

class ValhallaTopologyRoutingTest {
    // Polyline6 for (26,84) to (26,84.01).
    private static final String SHAPE = "_g|qp@_o}e_D?_pR";
    private static final TopologyRouting.Point START = new TopologyRouting.Point(26, 84);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void nearbyResidentialPinRetainsAccessTimeAndDistance() {
        var destination = new TopologyRouting.Point(26, 84.0103);
        var ride =
                ValhallaTopologyRouting.verifiedRide(
                        trip(SHAPE),
                        START,
                        destination,
                        (from, to) -> Optional.of(new TopologyRouting.Ride(45, 40)));
        assertThat(ride).isPresent();
        assertThat(ride.orElseThrow().seconds()).isEqualTo(345.0);
        assertThat(ride.orElseThrow().metres()).isEqualTo(1040.0);
    }

    @Test
    void rejectsRemoteSnappedEndpointsAndIncompleteShapes() {
        var destination = new TopologyRouting.Point(26, 84.01);
        assertThat(
                        ValhallaTopologyRouting.verifiedRide(
                                trip(SHAPE),
                                START,
                                new TopologyRouting.Point(26, 84.012),
                                (a, b) -> Optional.empty()))
                .isEmpty();
        assertThat(
                        ValhallaTopologyRouting.verifiedRide(
                                trip(SHAPE),
                                new TopologyRouting.Point(26.002, 84),
                                destination,
                                (a, b) -> Optional.empty()))
                .isEmpty();
        for (String malformed : List.of("", "?", SHAPE + "_", SHAPE + "!")) {
            assertThat(
                            ValhallaTopologyRouting.verifiedRide(
                                    trip(malformed),
                                    START,
                                    destination,
                                    (a, b) -> Optional.empty()))
                    .isEmpty();
        }
    }

    @Test
    void rejectsNearbyPinWithoutWalkableConnectionAndAllowsEntranceTolerance() {
        var destination = new TopologyRouting.Point(26, 84.0103);
        assertThat(
                        ValhallaTopologyRouting.verifiedRide(
                                trip(SHAPE), START, destination, (a, b) -> Optional.empty()))
                .isEmpty();
        assertThat(
                        ValhallaTopologyRouting.verifiedRide(
                                trip(SHAPE),
                                START,
                                destination,
                                (a, b) -> Optional.of(new TopologyRouting.Ride(1, 1))))
                .isEmpty();
        assertThat(
                        ValhallaTopologyRouting.verifiedRide(
                                trip(SHAPE),
                                START,
                                destination,
                                (a, b) -> Optional.of(new TopologyRouting.Ride(400, 350))))
                .isEmpty();
        assertThat(
                        ValhallaTopologyRouting.verifiedRide(
                                trip(SHAPE),
                                START,
                                new TopologyRouting.Point(26, 84.01005),
                                (a, b) -> Optional.empty()))
                .isPresent();
    }

    @Test
    void rejectsZeroDurationOrImpossibleLengthForSeparatedEndpoints() {
        var destination = new TopologyRouting.Point(26, 84.01);
        for (var summary :
                List.of(Map.of("time", 0, "length", 1), Map.of("time", 300, "length", 0))) {
            var malformed =
                    MAPPER.valueToTree(
                            Map.of("summary", summary, "legs", List.of(Map.of("shape", SHAPE))));
            assertThat(
                            ValhallaTopologyRouting.verifiedRide(
                                    malformed, START, destination, (a, b) -> Optional.empty()))
                    .isEmpty();
        }
    }

    @Test
    void widerSearchRequiresMappedConnectionAndDistinguishesOutage() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var pedestrianStatus = new java.util.concurrent.atomic.AtomicInteger(400);
        var pedestrianError =
                new java.util.concurrent.atomic.AtomicReference<>(
                        "No suitable edges near location");
        var roadStatus = new java.util.concurrent.atomic.AtomicInteger(200);
        var mapped = new java.util.concurrent.atomic.AtomicBoolean(false);
        var wrongEndpoint = new java.util.concurrent.atomic.AtomicBoolean(false);
        server.createContext(
                "/route",
                exchange -> {
                    var input = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
                    boolean pedestrian = "pedestrian".equals(input.path("costing").asText());
                    boolean retry =
                            pedestrian
                                    && input.path("locations").get(1).path("radius").asInt() > 10;
                    int status =
                            retry && mapped.get()
                                    ? 200
                                    : pedestrian ? pedestrianStatus.get() : roadStatus.get();
                    var walking =
                            Map.of(
                                    "summary",
                                    Map.of("time", 45, "length", 0.04),
                                    "legs",
                                    List.of(Map.of("shape", "_g|qp@_`qf_D?wQ")));
                    byte[] body =
                            MAPPER.writeValueAsString(
                                            status == 200
                                                    ? Map.of(
                                                            "trip",
                                                            pedestrian && !wrongEndpoint.get()
                                                                    ? walking
                                                                    : trip(SHAPE))
                                                    : Map.of("error", pedestrianError.get()))
                                    .getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(status, body.length);
                    try (var output = exchange.getResponseBody()) {
                        output.write(body);
                    }
                });
        server.start();
        try {
            var routing =
                    new ValhallaTopologyRouting(
                            new RoadTopologySettings(
                                    null,
                                    true,
                                    "http://127.0.0.1:" + server.getAddress().getPort(),
                                    "motor_scooter",
                                    "fixture",
                                    true),
                            MAPPER);
            var doorstep = new TopologyRouting.Point(26, 84.0103);
            assertThat(routing.route(START, doorstep)).isEmpty();
            assertThat(routing.deliveryRoute(START, doorstep).unreachable()).isTrue();
            mapped.set(true);
            var accepted = routing.deliveryRoute(START, doorstep);
            assertThat(accepted.ride()).isPresent();
            assertThat(accepted.ride().orElseThrow().seconds()).isEqualTo(345);
            wrongEndpoint.set(true);
            assertThat(routing.deliveryRoute(START, doorstep).unreachable()).isTrue();
            wrongEndpoint.set(false);
            mapped.set(false);
            assertThat(
                            routing.deliveryRoute(START, new TopologyRouting.Point(26, 84.01075))
                                    .unreachable())
                    .isTrue();
            pedestrianError.set("No path could be found for input");
            assertThat(routing.deliveryRoute(START, doorstep).unreachable()).isTrue();
            pedestrianError.set("No suitable edges near location");
            pedestrianStatus.set(503);
            var outage = routing.deliveryRoute(START, doorstep);
            assertThat(outage.ride()).isEmpty();
            assertThat(outage.unreachable()).isFalse();
            // A motorcycle failure is ambiguous: either the branch or destination may
            // be uncorrelatable. Only a verified road route can establish a pin failure.
            roadStatus.set(400);
            assertThat(routing.deliveryRoute(START, doorstep).ride()).isEmpty();
            assertThat(routing.deliveryRoute(START, doorstep).unreachable()).isFalse();
            pedestrianError.set("No path could be found for input");
            assertThat(routing.deliveryRoute(START, doorstep).unreachable()).isFalse();
            roadStatus.set(200);
            pedestrianStatus.set(400);
            var unverifiedOrigin = new TopologyRouting.Point(26, 83.99);
            assertThat(routing.deliveryRoute(unverifiedOrigin, doorstep).ride()).isEmpty();
            assertThat(routing.deliveryRoute(unverifiedOrigin, doorstep).unreachable()).isFalse();
            assertThat(routing.deliveryRoute(START, doorstep).unreachable()).isTrue();
        } finally {
            server.stop(0);
        }
    }

    private static JsonNode trip(String shape) {
        return MAPPER.valueToTree(
                Map.of(
                        "summary", Map.of("time", 300, "length", 1),
                        "legs", List.of(Map.of("shape", shape))));
    }
}
