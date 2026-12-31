package com.gokulsweets.restaurant.delivery.topology;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

class ValhallaTopologyRoutingTest {
    // Polyline6 for (26,84) to (26,84.01).
    private static final String SHAPE = "_g|qp@_o}e_D?_pR";
    private static final TopologyRouting.Point START = new TopologyRouting.Point(26, 84);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void nearbyResidentialPinRetainsAccessTimeAndDistance() {
        var destination = new TopologyRouting.Point(26, 84.0103);
        var ride = ValhallaTopologyRouting.verifiedRide(trip(SHAPE), START, destination);
        assertThat(ride).isPresent();
        assertThat(ride.orElseThrow().seconds()).isBetween(329.0, 332.0);
        assertThat(ride.orElseThrow().metres()).isBetween(1029.0, 1032.0);
    }

    @Test
    void rejectsRemoteSnappedEndpointsAndIncompleteShapes() {
        var destination = new TopologyRouting.Point(26, 84.01);
        assertThat(
                        ValhallaTopologyRouting.verifiedRide(
                                trip(SHAPE), START, new TopologyRouting.Point(26, 84.012)))
                .isEmpty();
        assertThat(
                        ValhallaTopologyRouting.verifiedRide(
                                trip(SHAPE), new TopologyRouting.Point(26.002, 84), destination))
                .isEmpty();
        for (String malformed : List.of("", "?", SHAPE + "_", SHAPE + "!")) {
            assertThat(ValhallaTopologyRouting.verifiedRide(trip(malformed), START, destination))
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
