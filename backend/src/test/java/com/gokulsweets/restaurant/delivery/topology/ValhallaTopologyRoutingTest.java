package com.gokulsweets.restaurant.delivery.topology;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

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

    private static JsonNode trip(String shape) {
        return MAPPER.valueToTree(
                Map.of(
                        "summary", Map.of("time", 300, "length", 1),
                        "legs", List.of(Map.of("shape", shape))));
    }
}
