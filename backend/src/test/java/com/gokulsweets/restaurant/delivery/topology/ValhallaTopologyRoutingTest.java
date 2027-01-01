package com.gokulsweets.restaurant.delivery.topology;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.gokulsweets.restaurant.delivery.DispatchTravelMatrix;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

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
        var merchantResidual = new java.util.concurrent.atomic.AtomicBoolean(false);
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
                                    List.of(
                                            Map.of(
                                                    "shape",
                                                    merchantResidual.get()
                                                            ? (input.path("locations")
                                                                                    .get(0)
                                                                                    .path("lon")
                                                                                    .asDouble()
                                                                            < 84
                                                                    ? "_g|qp@k_}e_D?sN"
                                                                    : "_g|qp@_`qf_D?sN")
                                                            : input.path("locations")
                                                                                    .get(0)
                                                                                    .path("lon")
                                                                                    .asDouble()
                                                                            < 84
                                                                    ? "_g|qp@g||e_D?wQ"
                                                                    : "_g|qp@_`qf_D?wQ")));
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
            var entranceOrigin = new TopologyRouting.Point(26, 83.9997);
            var exactDestination = new TopologyRouting.Point(26, 84.01);
            assertThat(routing.route(entranceOrigin, exactDestination)).isEmpty();
            assertThat(routing.deliveryRoute(entranceOrigin, exactDestination).ride()).isPresent();
            // A merchant building pin can be further from the mapped pedestrian entrance.
            // This never becomes a general customer-side snapping allowance.
            merchantResidual.set(true);
            var merchantBuilding = new TopologyRouting.Point(26, 83.9995);
            var merchantRide = routing.deliveryRoute(merchantBuilding, exactDestination);
            assertThat(merchantRide.ride()).isPresent();
            assertThat(merchantRide.ride().orElseThrow().seconds()).isGreaterThan(405);
            assertThat(
                            routing.deliveryRoute(START, new TopologyRouting.Point(26, 84.0105))
                                    .unreachable())
                    .isTrue();
            assertThat(
                            routing.deliveryRoute(
                                            new TopologyRouting.Point(26, 83.9991),
                                            exactDestination)
                                    .ride())
                    .isEmpty();
            merchantResidual.set(false);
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

    @Test
    void merchantEntranceAllowanceIsDirectionalAndScopedToTheExplicitBranch() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(
                "/route",
                exchange -> {
                    var input = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
                    boolean departure = input.path("locations").get(0).path("lon").asDouble() < 84;
                    var walking =
                            Map.of(
                                    "summary",
                                    Map.of("time", 45, "length", 0.04),
                                    "legs",
                                    List.of(
                                            Map.of(
                                                    "shape",
                                                    departure
                                                            ? "_g|qp@k_}e_D?sN"
                                                            : "_g|qp@_o}e_D?rN")));
                    byte[] bytes = MAPPER.writeValueAsBytes(Map.of("trip", walking));
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (var output = exchange.getResponseBody()) {
                        output.write(bytes);
                    }
                });
        server.createContext(
                "/sources_to_targets",
                exchange -> {
                    var input = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
                    var sources = input.path("sources");
                    var targets = input.path("targets");
                    var rows = new java.util.ArrayList<List<Map<String, Object>>>();
                    for (int i = 0; i < sources.size(); i++) {
                        var row = new java.util.ArrayList<Map<String, Object>>();
                        for (int j = 0; j < targets.size(); j++) {
                            boolean forward = sources.get(i).path("lon").asDouble() < 84;
                            row.add(
                                    Map.of(
                                            "from_index",
                                            i,
                                            "to_index",
                                            j,
                                            "time",
                                            300,
                                            "distance",
                                            1,
                                            "begin_lat",
                                            26,
                                            "begin_lon",
                                            forward ? 84 : 84.01,
                                            "end_lat",
                                            26,
                                            "end_lon",
                                            forward ? 84.01 : 84));
                        }
                        rows.add(row);
                    }
                    byte[] bytes =
                            MAPPER.writeValueAsBytes(
                                    Map.of("units", "kilometers", "sources_to_targets", rows));
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (var output = exchange.getResponseBody()) {
                        output.write(bytes);
                    }
                });
        server.start();
        try {
            var settings = mock(RoadTopologySettings.class);
            when(settings.ready()).thenReturn(true);
            when(settings.verified()).thenReturn(true);
            when(settings.costing()).thenReturn("motor_scooter");
            when(settings.routingUrl())
                    .thenReturn("http://127.0.0.1:" + server.getAddress().getPort());
            var routing = new ValhallaTopologyRouting(settings, MAPPER);
            var points =
                    List.of(
                            new TopologyRouting.Point(26, 83.9995),
                            new TopologyRouting.Point(26, 84.01));
            var accepted = routing.dispatchMatrix(points, 0).orElseThrow();
            assertThat(accepted[0][1].seconds()).isGreaterThan(405);
            assertThat(accepted[1][0].seconds()).isGreaterThan(405);
            var reversed = routing.dispatchMatrix(points.reversed(), 1).orElseThrow();
            assertThat(reversed[0][1].seconds()).isEqualTo(accepted[1][0].seconds());
            assertThat(reversed[1][0].seconds()).isEqualTo(accepted[0][1].seconds());
            var customer = routing.dispatchMatrix(points, 1).orElseThrow();
            assertThat(customer[0][1]).isNull();
            assertThat(customer[1][0]).isNull();
        } finally {
            server.stop(0);
        }
    }

    @Test
    void verifiedDispatchReusesPrivateProviderAndKeepsDirectionalMissingLegs() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var status = new java.util.concurrent.atomic.AtomicInteger(200);
        var blocked = new java.util.concurrent.atomic.AtomicBoolean();
        var destination = new TopologyRouting.Point(26, 84.01);
        server.createContext(
                "/sources_to_targets",
                exchange -> {
                    calls.incrementAndGet();
                    var input = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
                    assertThat(input.path("costing").asText()).isEqualTo("motor_scooter");
                    assertThat(input.path("verbose").asBoolean()).isTrue();
                    var rows = new java.util.ArrayList<List<Map<String, Object>>>();
                    var sources = input.path("sources");
                    var targets = input.path("targets");
                    for (int i = 0; i < sources.size(); i++) {
                        var row = new java.util.ArrayList<Map<String, Object>>();
                        for (int j = 0; j < targets.size(); j++) {
                            boolean forward = sources.get(i).path("lon").asDouble() == 84;
                            row.add(
                                    Map.of(
                                            "from_index",
                                            i,
                                            "to_index",
                                            j,
                                            "time",
                                            forward ? 300 : 420,
                                            "distance",
                                            forward ? 1 : 1.2,
                                            "begin_lat",
                                            26,
                                            "begin_lon",
                                            forward ? 84 : blocked.get() ? 84.03 : 84.01,
                                            "end_lat",
                                            26,
                                            "end_lon",
                                            forward ? 84.01 : 84));
                        }
                        rows.add(row);
                    }
                    byte[] bytes =
                            MAPPER.writeValueAsBytes(
                                    Map.of("units", "kilometers", "sources_to_targets", rows));
                    exchange.sendResponseHeaders(status.get(), bytes.length);
                    try (var output = exchange.getResponseBody()) {
                        output.write(bytes);
                    }
                });
        server.start();
        try {
            var settings = mock(RoadTopologySettings.class);
            when(settings.ready()).thenReturn(true);
            when(settings.verified()).thenReturn(true);
            when(settings.costing()).thenReturn("motor_scooter");
            when(settings.routingUrl())
                    .thenReturn("http://127.0.0.1:" + server.getAddress().getPort());
            var adapter = new DispatchTravelMatrix(new ValhallaTopologyRouting(settings, MAPPER));
            ReflectionTestUtils.setField(adapter, "routingUrl", "");
            var points =
                    List.of(
                            new DispatchTravelMatrix.Point(START.latitude(), START.longitude()),
                            new DispatchTravelMatrix.Point(
                                    destination.latitude(), destination.longitude()));
            var verified = adapter.compute(points, 0);
            assertThat(verified.canOffer()).isTrue();
            assertThat(verified.roadBased()).isTrue();
            assertThat(verified.matrix().seconds()[0][1]).isEqualTo(375);
            assertThat(verified.matrix().seconds()[1][0]).isEqualTo(525);
            assertThat(verified.matrix().metres()[1][0]).isEqualTo(1200);
            blocked.set(true);
            var partial = adapter.compute(points, 0);
            assertThat(partial.matrix().seconds()[0][1]).isEqualTo(375);
            assertThat(partial.matrix().seconds()[1][0]).isEqualTo(-1);
            status.set(503);
            assertThat(adapter.compute(points, 0).canOffer()).isFalse();
            when(settings.verified()).thenReturn(false);
            int previousCalls = calls.get();
            assertThat(adapter.compute(points, 0).canOffer()).isFalse();
            assertThat(calls.get()).isEqualTo(previousCalls);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void distantRiderAndFailedBlocksDoNotDiscardVerifiedLocalLegs() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var errorCode = new java.util.concurrent.atomic.AtomicInteger(154);
        server.createContext(
                "/sources_to_targets",
                exchange -> {
                    var input = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
                    var source = input.path("sources");
                    var target = input.path("targets");
                    boolean distant = false;
                    for (var a : source)
                        for (var b : target)
                            if (Math.abs(a.path("lon").asDouble() - b.path("lon").asDouble()) > 2)
                                distant = true;
                    int status = distant ? (errorCode.get() == 503 ? 503 : 400) : 200;
                    Object body;
                    if (distant) {
                        body =
                                Map.of(
                                        "error_code",
                                        errorCode.get(),
                                        "error",
                                        "matrix request rejected");
                    } else {
                        var rows = new java.util.ArrayList<List<Map<String, Object>>>();
                        for (int i = 0; i < source.size(); i++) {
                            var row = new java.util.ArrayList<Map<String, Object>>();
                            for (int j = 0; j < target.size(); j++) {
                                var a = source.get(i);
                                var b = target.get(j);
                                row.add(
                                        Map.of(
                                                "from_index",
                                                i,
                                                "to_index",
                                                j,
                                                "time",
                                                300,
                                                "distance",
                                                2,
                                                "begin_lat",
                                                a.path("lat").asDouble(),
                                                "begin_lon",
                                                a.path("lon").asDouble(),
                                                "end_lat",
                                                b.path("lat").asDouble(),
                                                "end_lon",
                                                b.path("lon").asDouble()));
                            }
                            rows.add(row);
                        }
                        body = Map.of("units", "kilometers", "sources_to_targets", rows);
                    }
                    byte[] bytes = MAPPER.writeValueAsBytes(body);
                    exchange.sendResponseHeaders(status, bytes.length);
                    try (var output = exchange.getResponseBody()) {
                        output.write(bytes);
                    }
                });
        server.start();
        try {
            var settings = mock(RoadTopologySettings.class);
            when(settings.ready()).thenReturn(true);
            when(settings.verified()).thenReturn(true);
            when(settings.costing()).thenReturn("motor_scooter");
            when(settings.routingUrl())
                    .thenReturn("http://127.0.0.1:" + server.getAddress().getPort());
            var adapter = new DispatchTravelMatrix(new ValhallaTopologyRouting(settings, MAPPER));
            ReflectionTestUtils.setField(adapter, "routingUrl", "");
            var points =
                    List.of(
                            new DispatchTravelMatrix.Point(26, 84),
                            new DispatchTravelMatrix.Point(26, 84.01),
                            new DispatchTravelMatrix.Point(26, 90));
            for (int code : List.of(154, 170, 171, 442)) {
                errorCode.set(code);
                var result = adapter.compute(points, 0);
                assertThat(result.canOffer()).isTrue();
                assertThat(result.matrix().seconds()[0][1]).isEqualTo(375);
                assertThat(result.matrix().seconds()[1][0]).isEqualTo(375);
                assertThat(result.matrix().seconds()[2][0]).isEqualTo(-1);
            }
            var multiBlock =
                    new java.util.ArrayList<>(java.util.Collections.nCopies(13, points.getFirst()));
            multiBlock.set(1, points.get(1));
            multiBlock.add(points.getLast());
            errorCode.set(503);
            var result = adapter.compute(multiBlock, 0);
            assertThat(result.canOffer()).isTrue();
            assertThat(result.matrix().seconds()[0][1]).isEqualTo(375);
            assertThat(result.matrix().seconds()[13][0]).isEqualTo(-1);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stalledMatrixBodyDoesNotConsumeIndependentBranchLegs() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var workers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
        var release = new java.util.concurrent.CountDownLatch(1);
        var slowCalls = new java.util.concurrent.atomic.AtomicInteger();
        var essentialCalls = new java.util.concurrent.ConcurrentLinkedQueue<String>();
        server.setExecutor(workers);
        server.createContext(
                "/sources_to_targets",
                exchange -> {
                    try {
                        var input = MAPPER.readTree(exchange.getRequestBody().readAllBytes());
                        var sources = input.path("sources");
                        var targets = input.path("targets");
                        boolean slow = false;
                        for (var a : sources)
                            for (var b : targets)
                                if (Math.abs(a.path("lon").asDouble() - b.path("lon").asDouble())
                                        > 2) slow = true;
                        if (slow) {
                            slowCalls.incrementAndGet();
                            exchange.sendResponseHeaders(200, 100);
                            // Leave the body unfinished until after the adapter returns.
                            release.await(20, java.util.concurrent.TimeUnit.SECONDS);
                            return;
                        }
                        essentialCalls.add(sources.size() + "x" + targets.size());
                        var rows = new java.util.ArrayList<List<Map<String, Object>>>();
                        for (int i = 0; i < sources.size(); i++) {
                            var row = new java.util.ArrayList<Map<String, Object>>();
                            for (int j = 0; j < targets.size(); j++) {
                                var a = sources.get(i);
                                var b = targets.get(j);
                                row.add(
                                        Map.of(
                                                "from_index",
                                                i,
                                                "to_index",
                                                j,
                                                "time",
                                                300,
                                                "distance",
                                                2,
                                                "begin_lat",
                                                a.path("lat").asDouble(),
                                                "begin_lon",
                                                a.path("lon").asDouble(),
                                                "end_lat",
                                                b.path("lat").asDouble(),
                                                "end_lon",
                                                b.path("lon").asDouble()));
                            }
                            rows.add(row);
                        }
                        byte[] bytes =
                                MAPPER.writeValueAsBytes(
                                        Map.of("units", "kilometers", "sources_to_targets", rows));
                        exchange.sendResponseHeaders(200, bytes.length);
                        exchange.getResponseBody().write(bytes);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    } catch (java.io.IOException cancelled) {
                        // The timed-out HTTP exchange may close while the fake provider is stalled.
                    } finally {
                        exchange.close();
                    }
                });
        server.start();
        try {
            var settings = mock(RoadTopologySettings.class);
            when(settings.ready()).thenReturn(true);
            when(settings.verified()).thenReturn(true);
            when(settings.costing()).thenReturn("motor_scooter");
            when(settings.routingUrl())
                    .thenReturn("http://127.0.0.1:" + server.getAddress().getPort());
            var adapter = new DispatchTravelMatrix(new ValhallaTopologyRouting(settings, MAPPER));
            ReflectionTestUtils.setField(adapter, "routingUrl", "");
            // The first group fails, while the second contains a dispatchable local point.
            var points =
                    new java.util.ArrayList<>(
                            java.util.Collections.nCopies(
                                    13, new DispatchTravelMatrix.Point(26, 84)));
            points.set(1, new DispatchTravelMatrix.Point(26, 90));
            points.add(new DispatchTravelMatrix.Point(26, 84.01));
            var result = adapter.compute(points, 0);
            assertThat(slowCalls.get()).isPositive();
            assertThat(essentialCalls).contains("1x1");
            assertThat(result.canOffer()).isTrue();
            assertThat(result.matrix().seconds()[0][13]).isEqualTo(375);
            assertThat(result.matrix().seconds()[13][0]).isEqualTo(375);
            assertThat(result.matrix().seconds()[1][0]).isEqualTo(-1);
        } finally {
            release.countDown();
            server.stop(0);
            workers.close();
        }
    }

    private static JsonNode trip(String shape) {
        return MAPPER.valueToTree(
                Map.of(
                        "summary", Map.of("time", 300, "length", 1),
                        "legs", List.of(Map.of("shape", shape))));
    }
}
