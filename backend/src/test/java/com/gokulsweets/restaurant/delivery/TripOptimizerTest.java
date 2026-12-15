package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

class TripOptimizerTest {
    private final TripOptimizer optimizer = new TripOptimizer();
    private final long now = 10000;

    private TripOptimizer.Matrix matrix() {
        // Store at 0; destinations 1,4,5 are clustered, 2 and 3 are in opposite directions.
        int[] positions = {0, 3000, -4000, -5500, 3200, 3400};
        long[][] distances = new long[6][6], times = new long[6][6];
        for (int i = 0; i < 6; i++)
            for (int j = 0; j < 6; j++) {
                distances[i][j] = Math.abs(positions[i] - positions[j]);
                times[i][j] = distances[i][j] / 5;
            }
        return new TripOptimizer.Matrix(times, distances);
    }

    private List<TripOptimizer.Order> orders(long firstHold, long firstDeadline) {
        return List.of(
                new TripOptimizer.Order(1, now, firstDeadline, firstHold, 1, 1),
                new TripOptimizer.Order(2, now + 900, now + 2600, 1200, 1, 2),
                new TripOptimizer.Order(3, now + 1800, now + 3400, 1200, 1, 3),
                new TripOptimizer.Order(4, now + 1800, now + 3600, 1200, 1, 4),
                new TripOptimizer.Order(5, now + 1800, now + 3600, 1200, 1, 5));
    }

    private List<TripOptimizer.Rider> riders(int count, int capacity) {
        return LongStream.rangeClosed(1, count)
                .mapToObj(
                        i ->
                                new TripOptimizer.Rider(
                                        i, now, 0, capacity, Set.of(1L, 2L, 3L, 4L, 5L), 0))
                .toList();
    }

    @Test
    void fiveOrderExampleGroupsThreeNearbyAddressesWithThreeAndFiveRiders() {
        for (int count : List.of(3, 5)) {
            var plan =
                    optimizer.optimize(orders(2400, now + 3000), riders(count, 3), matrix(), now);
            assertThat(plan.unserved()).isEmpty();
            assertThat(plan.trips()).hasSize(3);
            assertThat(plan.trips())
                    .anySatisfy(
                            t ->
                                    assertThat(
                                                    t.stops().stream()
                                                            .map(TripOptimizer.Stop::orderId)
                                                            .collect(Collectors.toSet()))
                                            .containsExactlyInAnyOrder(1L, 4L, 5L));
            assertThat(
                            plan.trips().stream()
                                    .flatMap(t -> t.stops().stream())
                                    .map(TripOptimizer.Stop::orderId)
                                    .distinct()
                                    .count())
                    .isEqualTo(5);
            assertThat(plan.trips().stream().map(TripOptimizer.Trip::riderId).distinct().count())
                    .isEqualTo(plan.trips().size());
        }
    }

    @Test
    void strictDeadlineHoldingAndVehicleLimitsPreventUnsafeGrouping() {
        var plan = optimizer.optimize(orders(600, now + 1000), riders(5, 3), matrix(), now);
        assertThat(plan.unserved()).isEmpty();
        assertThat(plan.trips())
                .anySatisfy(
                        t -> {
                            assertThat(t.stops())
                                    .extracting(TripOptimizer.Stop::orderId)
                                    .containsExactly(1L);
                        });
        var onePackage = optimizer.optimize(orders(2400, now + 3600), riders(5, 1), matrix(), now);
        assertThat(onePackage.trips()).allSatisfy(t -> assertThat(t.stops()).hasSize(1));
    }

    @Test
    void busyRiderArrivingAtReadinessCanBeatAnIdleRiderWaiting() {
        var order = List.of(new TripOptimizer.Order(4, now + 1800, now + 3600, 1200, 1, 4));
        var riders =
                List.of(
                        new TripOptimizer.Rider(1, now, 0, 3, Set.of(4L), 0),
                        new TripOptimizer.Rider(2, now + 1750, 0, 3, Set.of(4L), 0),
                        new TripOptimizer.Rider(3, now + 4000, 0, 3, Set.of(4L), 0));
        assertThat(optimizer.optimize(order, riders, matrix(), now).trips())
                .extracting(TripOptimizer.Trip::riderId)
                .containsExactly(2L);
    }

    @Test
    void eligibilityAndInaccessibleRoadsLeaveOrdersUnserved() {
        var riders = List.of(new TripOptimizer.Rider(1, now, 0, 3, Set.of(4L, 5L), 0));
        var plan = optimizer.optimize(orders(2400, now + 3600), riders, matrix(), now);
        assertThat(plan.unserved()).containsExactlyInAnyOrder(1L, 2L, 3L);
        var disconnected = matrix();
        disconnected.seconds()[0][4] = -1;
        disconnected.seconds()[0][5] = -1;
        assertThat(optimizer.optimize(orders(2400, now + 3600), riders, disconnected, now).trips())
                .isEmpty();
    }

    @Test
    void staggeredArrivalRequiresPreviouslyAcceptedOrderInRevisedOffer() {
        var initial =
                optimizer.optimize(
                        List.of(orders(2400, now + 3600).getFirst()), riders(1, 3), matrix(), now);
        assertThat(initial.trips()).hasSize(1);
        var later =
                orders(2400, now + 3600).stream()
                        .filter(o -> Set.of(1L, 4L, 5L).contains(o.id()))
                        .toList();
        var revised = optimizer.optimize(later, riders(1, 3), matrix(), now + 900, Set.of(1L));
        assertThat(revised.trips()).hasSize(1);
        assertThat(revised.trips().getFirst().stops())
                .extracting(TripOptimizer.Stop::orderId)
                .containsExactlyInAnyOrder(1L, 4L, 5L);
        var unsafe =
                orders(600, now + 1000).stream()
                        .filter(o -> Set.of(1L, 4L, 5L).contains(o.id()))
                        .toList();
        assertThat(
                        optimizer
                                .optimize(unsafe, riders(1, 3), matrix(), now + 900, Set.of(1L))
                                .trips())
                .isEmpty();
    }

    @Test
    void delayedRiderLosesSelectionToEarlierReturningRider() {
        var order = List.of(new TripOptimizer.Order(4, now + 1800, now + 3600, 1200, 1, 4));
        var riders =
                List.of(
                        new TripOptimizer.Rider(1, now + 3100, 0, 3, Set.of(4L), 0),
                        new TripOptimizer.Rider(2, now + 1750, 0, 3, Set.of(4L), 0),
                        new TripOptimizer.Rider(3, now + 2400, 0, 3, Set.of(4L), 0));
        assertThat(optimizer.optimize(order, riders, matrix(), now).trips())
                .extracting(TripOptimizer.Trip::riderId)
                .containsExactly(2L);
    }

    @Test
    void scheduledWindowNeverArrivesEarly() {
        var order = new TripOptimizer.Order(1, now, now + 1800, now + 3000, 2400, 1, 1);
        var result = optimizer.optimize(List.of(order), riders(1, 3), matrix(), now);
        assertThat(result.trips().getFirst().stops().getFirst().eta())
                .isGreaterThanOrEqualTo(now + 1800);
        var cannotHold = new TripOptimizer.Order(1, now, now + 1800, now + 3000, 300, 1, 1);
        assertThat(optimizer.optimize(List.of(cannotHold), riders(1, 3), matrix(), now).trips())
                .isEmpty();
    }

    @Test
    void laterWindowCanBeFeasibleOnlyAfterAnotherStop() {
        var later = new TripOptimizer.Order(1, now, now + 1800, now + 2700, 1200, 1, 1);
        var initial = new TripOptimizer.Order(2, now, now, now + 1500, 1200, 1, 2);
        var matrix =
                new TripOptimizer.Matrix(
                        new long[][] {{0, 120, 600}, {120, 0, 480}, {600, 480, 0}},
                        new long[][] {{0, 600, 3000}, {600, 0, 2400}, {3000, 2400, 0}});
        var fleet = List.of(new TripOptimizer.Rider(1, now, 0, 3, Set.of(1L, 2L), 0));
        assertThat(optimizer.feasible(later, fleet, matrix, now)).isFalse();
        var filtered =
                List.of(later, initial).stream()
                        .filter(
                                o ->
                                        optimizer.groupFeasible(
                                                o, List.of(later, initial), fleet, matrix, now))
                        .toList();
        assertThat(optimizer.optimize(filtered, fleet, matrix, now).trips().getFirst().stops())
                .extracting(TripOptimizer.Stop::orderId)
                .containsExactly(2L, 1L);
    }

    @Test
    void shortlistIncludesLateRankedDependencyRatherThanTwelveImpossibleSingletons() {
        var pool = new ArrayList<TripOptimizer.Order>();
        for (long id = 1; id <= 12; id++) {
            pool.add(new TripOptimizer.Order(id, now, now + 1800, now + 2700, 1200, 1, 1));
        }
        pool.add(new TripOptimizer.Order(13, now, now, now + 3000, 1200, 1, 2));
        var matrix =
                new TripOptimizer.Matrix(
                        new long[][] {{0, 120, 600}, {120, 0, 480}, {600, 480, 0}},
                        new long[][] {{0, 600, 3000}, {600, 0, 2400}, {3000, 2400, 0}});
        var fleet =
                List.of(
                        new TripOptimizer.Rider(
                                1,
                                now,
                                0,
                                3,
                                pool.stream()
                                        .map(TripOptimizer.Order::id)
                                        .collect(Collectors.toSet()),
                                0));
        var selection = optimizer.selectCandidates(pool, fleet, matrix, now, Set.of());
        assertThat(selection.selected())
                .hasSize(12)
                .extracting(TripOptimizer.Order::id)
                .contains(1L, 13L);
        assertThat(selection.feasibleIds()).hasSize(13);
        assertThat(optimizer.optimize(selection.selected(), fleet, matrix, now).trips())
                .singleElement()
                .satisfies(
                        trip ->
                                assertThat(trip.stops())
                                        .extracting(TripOptimizer.Stop::orderId)
                                        .contains(1L, 13L));
    }

    @Test
    void revisionReservesLateRankedExpansionWithBothCommittedStops() {
        var pool = new ArrayList<TripOptimizer.Order>();
        for (long id = 1; id <= 13; id++) {
            pool.add(new TripOptimizer.Order(id, now, now + 1800, now + 2700, 1200, 1, 1));
        }
        // The only viable rider for the original commitments can serve the last-ranked partner.
        pool.add(new TripOptimizer.Order(14, now, now, now + 3000, 1200, 1, 2));
        var matrix =
                new TripOptimizer.Matrix(
                        new long[][] {{0, 120, 600}, {120, 0, 480}, {600, 480, 0}},
                        new long[][] {{0, 600, 3000}, {600, 0, 2400}, {3000, 2400, 0}});
        var fleet =
                List.of(
                        new TripOptimizer.Rider(
                                1,
                                now,
                                0,
                                3,
                                pool.stream()
                                        .map(TripOptimizer.Order::id)
                                        .collect(Collectors.toSet()),
                                0));
        var mandatory = Set.of(1L, 2L);
        var selection = optimizer.selectCandidates(pool, fleet, matrix, now, mandatory);
        assertThat(selection.selected())
                .hasSizeLessThanOrEqualTo(12)
                .extracting(TripOptimizer.Order::id)
                .contains(1L, 2L, 14L);
        assertThat(optimizer.optimize(selection.selected(), fleet, matrix, now, mandatory).trips())
                .singleElement()
                .satisfies(
                        trip ->
                                assertThat(trip.stops())
                                        .extracting(TripOptimizer.Stop::orderId)
                                        .containsExactlyInAnyOrder(1L, 2L, 14L));
    }
}
