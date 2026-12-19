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
    void earliestSafePickupWinsBeforeCostAndDoesNotDependOnInputOrder() {
        var urgent = new TripOptimizer.Order(1, now, now + 1800, 180, 1, 1);
        var cheaper = new TripOptimizer.Order(2, now, now + 1800, 1200, 1, 2);
        long[][] travel = {{0, 250, 30}, {250, 0, 220}, {30, 220, 0}};
        var local = new TripOptimizer.Matrix(travel, travel);
        var riders =
                List.of(
                        new TripOptimizer.Rider(1, now, 0, 1, Set.of(1L, 2L), 60),
                        new TripOptimizer.Rider(2, now, 0, 1, Set.of(1L, 2L), 0));
        var plan = optimizer.optimize(List.of(cheaper, urgent), riders.subList(0, 1), local, now);
        assertThat(plan.unserved()).containsExactly(2L);
        var reordered =
                optimizer.optimize(List.of(urgent, cheaper), riders.subList(0, 1), local, now);
        assertThat(reordered).isEqualTo(plan);
        var fair = optimizer.optimize(List.of(urgent), riders, local, now);
        assertThat(fair.trips()).extracting(TripOptimizer.Trip::riderId).containsExactly(2L);
        assertThat(optimizer.optimize(List.of(urgent), riders.reversed(), local, now))
                .isEqualTo(fair);
    }

    @Test
    void equallyUrgentOrdersUseDispatchCostBeforeOrderId() {
        var expensive = new TripOptimizer.Order(1, now, now + 3000, 300, 1, 1);
        var cheaper = new TripOptimizer.Order(2, now, now + 3000, 300, 1, 2);
        var rider = new TripOptimizer.Rider(1, now, 0, 1, Set.of(1L, 2L), 0);
        var distances = new long[][] {{0, 8000, 600}, {8000, 0, 8600}, {600, 8600, 0}};
        var seconds = new long[][] {{0, 300, 45}, {300, 0, 310}, {45, 310, 0}};
        var travel = new TripOptimizer.Matrix(seconds, distances);

        var plan = optimizer.optimize(List.of(expensive, cheaper), List.of(rider), travel, now);

        assertThat(plan.unserved()).containsExactly(1L);
        assertThat(optimizer.optimize(List.of(cheaper, expensive), List.of(rider), travel, now))
                .isEqualTo(plan);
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

    @Test
    void fleetShortlistReclaimsUnusedSlotsForThreeAndFiveRiders() {
        var matrix =
                new TripOptimizer.Matrix(
                        new long[][] {{0, 120}, {120, 0}}, new long[][] {{0, 600}, {600, 0}});
        for (int count : List.of(3, 5)) {
            var pool = new ArrayList<TripOptimizer.Order>();
            var fleet = new ArrayList<TripOptimizer.Rider>();
            long id = 1;
            for (int rider = 1; rider <= count; rider++) {
                Set<Long> eligible = new HashSet<>();
                for (int i = 0; i < (rider == 1 ? 12 : 3); i++) {
                    pool.add(
                            new TripOptimizer.Order(
                                    id, now, now, now + (rider == 1 ? 1800 : 1900), 1200, 1, 1));
                    eligible.add(id++);
                }
                fleet.add(new TripOptimizer.Rider(rider, now, 0, 3, eligible, 0));
            }
            var selection = optimizer.selectCandidates(pool, fleet, matrix, now, Set.of());
            assertThat(selection.selected()).hasSizeLessThanOrEqualTo(12);
            assertThat(selection.feasibleIds()).hasSize(pool.size());
            assertThat(selection.plan().trips()).hasSize(count);
            var assigned =
                    selection.plan().trips().stream()
                            .flatMap(t -> t.stops().stream())
                            .map(TripOptimizer.Stop::orderId)
                            .toList();
            assertThat(assigned)
                    .hasSize(Math.min(count * 3, 12))
                    .doesNotHaveDuplicates()
                    .contains(1L, 2L, 3L);
            for (var trip : selection.plan().trips()) {
                var rider =
                        fleet.stream()
                                .filter(r -> r.id() == trip.riderId())
                                .findFirst()
                                .orElseThrow();
                assertThat(trip.stops())
                        .hasSizeLessThanOrEqualTo(3)
                        .allMatch(stop -> rider.eligible().contains(stop.orderId()));
            }
        }
    }

    @Test
    void fleetAugmentationRetainsACompleteLateRankedWitness() {
        var pool = new ArrayList<TripOptimizer.Order>();
        for (long id = 1; id <= 12; id++) {
            pool.add(new TripOptimizer.Order(id, now, now, now + 1500, 1200, 1, 1));
        }
        pool.add(new TripOptimizer.Order(13, now, now + 1800, now + 2700, 1200, 1, 1));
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
                                LongStream.rangeClosed(1, 12).boxed().collect(Collectors.toSet()),
                                0),
                        new TripOptimizer.Rider(2, now, 0, 3, Set.of(13L, 14L), 0));
        var selection = optimizer.selectCandidates(pool, fleet, matrix, now, Set.of());
        assertThat(selection.plan().trips()).hasSize(2);
        assertThat(
                        selection.plan().trips().stream()
                                .filter(t -> t.riderId() == 2)
                                .findFirst()
                                .orElseThrow()
                                .stops())
                .extracting(TripOptimizer.Stop::orderId)
                .containsExactly(14L, 13L);
    }

    @Test
    void alternativeFleetSolveCanExchangeASharedWitnessStop() {
        var pool = new ArrayList<TripOptimizer.Order>();
        for (long id = 1; id <= 12; id++) {
            pool.add(new TripOptimizer.Order(id, now, now, now + 1750, 1200, 1, 2));
        }
        pool.add(new TripOptimizer.Order(13, now, now + 1800, now + 2700, 1200, 1, 1));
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
                                LongStream.rangeClosed(1, 12).boxed().collect(Collectors.toSet()),
                                0),
                        new TripOptimizer.Rider(2, now, 0, 3, Set.of(1L, 13L), 0));
        // The original exact solve can serve four by splitting the shared stop, but cannot
        // deliver order 13. The bounded alternative includes its complete route for rider 2.
        var selection = optimizer.selectCandidates(pool, fleet, matrix, now, Set.of());
        assertThat(selection.plan().trips()).hasSize(2);
        assertThat(
                        selection.plan().trips().stream()
                                .flatMap(t -> t.stops().stream())
                                .map(TripOptimizer.Stop::orderId)
                                .toList())
                .hasSize(5)
                .doesNotHaveDuplicates()
                .contains(1L, 13L);
    }

    @Test
    void deterministicFleetPermutationsPreserveAssignmentInvariants() {
        var matrix =
                new TripOptimizer.Matrix(
                        new long[][] {{0, 120, 240}, {120, 0, 120}, {240, 120, 0}},
                        new long[][] {{0, 600, 1200}, {600, 0, 600}, {1200, 600, 0}});
        for (int fleetSize : List.of(3, 5)) {
            for (int seed = 0; seed < 20; seed++) {
                var random = new Random(seed * 17L + fleetSize);
                var pool = new ArrayList<TripOptimizer.Order>();
                var eligibility = new ArrayList<Set<Long>>();
                for (int r = 0; r < fleetSize; r++) eligibility.add(new HashSet<>());
                for (long id = 1; id <= 24; id++) {
                    pool.add(
                            new TripOptimizer.Order(
                                    id, now, now, now + 1800 + id, 1200, 1, 1 + random.nextInt(2)));
                    int preferred = id <= 12 ? 0 : random.nextInt(fleetSize);
                    eligibility.get(preferred).add(id);
                    for (int r = 0; r < fleetSize; r++) {
                        if (random.nextDouble() < 0.1) eligibility.get(r).add(id);
                    }
                }
                var fleet = new ArrayList<TripOptimizer.Rider>();
                for (int r = 0; r < fleetSize; r++) {
                    fleet.add(
                            new TripOptimizer.Rider(
                                    r + 1, now, 0, 1 + random.nextInt(3), eligibility.get(r), 0));
                }
                var baseline = optimizer.optimize(pool.subList(0, 12), fleet, matrix, now);
                var selection = optimizer.selectCandidates(pool, fleet, matrix, now, Set.of());
                assertThat(selection.selected()).hasSizeLessThanOrEqualTo(12);
                assertThat(selection.plan().trips().stream().mapToInt(t -> t.stops().size()).sum())
                        .as("fleet %s, seed %s", fleetSize, seed)
                        .isGreaterThanOrEqualTo(
                                baseline.trips().stream().mapToInt(t -> t.stops().size()).sum());
                Set<Long> assigned = new HashSet<>(), usedRiders = new HashSet<>();
                for (var trip : selection.plan().trips()) {
                    var rider = fleet.get((int) trip.riderId() - 1);
                    assertThat(usedRiders.add(trip.riderId())).isTrue();
                    assertThat(trip.stops()).hasSizeLessThanOrEqualTo(rider.capacity());
                    for (var stop : trip.stops()) {
                        var order = pool.get((int) stop.orderId() - 1);
                        assertThat(assigned.add(order.id())).isTrue();
                        assertThat(rider.eligible()).contains(order.id());
                        assertThat(stop.eta()).isBetween(order.earliest(), order.deadline());
                        assertThat(trip.departure() - order.ready())
                                .isLessThanOrEqualTo(order.holdSeconds());
                    }
                }
            }
        }
    }

    @Test
    void singleAvailableRiderCanGroupUrgentOrderWithLaterCandidates() {
        var matrix =
                new TripOptimizer.Matrix(
                        new long[][] {{0, 120}, {120, 0}}, new long[][] {{0, 600}, {600, 0}});
        var pool = new ArrayList<TripOptimizer.Order>();
        Set<Long> eligible = new HashSet<>();
        for (long id = 1; id <= 14; id++) {
            pool.add(
                    new TripOptimizer.Order(
                            id, now, now, now + (id <= 12 ? 350 : 900), 1200, 1, 1));
            eligible.add(id);
        }
        var fleet = List.of(new TripOptimizer.Rider(1, now, 0, 3, eligible, 0));
        assertThat(
                        optimizer
                                .optimize(pool.subList(0, 12), fleet, matrix, now)
                                .trips()
                                .getFirst()
                                .stops())
                .hasSize(1);
        var selection = optimizer.selectCandidates(pool, fleet, matrix, now, Set.of());
        assertThat(selection.selected()).hasSizeLessThanOrEqualTo(12);
        assertThat(selection.feasibleIds()).hasSize(14);
        assertThat(selection.plan().trips())
                .singleElement()
                .satisfies(
                        trip ->
                                assertThat(trip.stops())
                                        .extracting(TripOptimizer.Stop::orderId)
                                        .containsExactly(1L, 13L, 14L));
    }

    @Test
    void singleRiderCanReplaceProvisionalRouteWithDisjointLargerGroup() {
        var matrix =
                new TripOptimizer.Matrix(
                        new long[][] {{0, 120, 1000}, {120, 0, 1120}, {1000, 1120, 0}},
                        new long[][] {{0, 600, 5000}, {600, 0, 5600}, {5000, 5600, 0}});
        var pool = new ArrayList<TripOptimizer.Order>();
        Set<Long> eligible = new HashSet<>();
        for (long id = 1; id <= 15; id++) {
            pool.add(
                    new TripOptimizer.Order(
                            id,
                            now,
                            now,
                            now + (id <= 12 ? 350 : 1500),
                            1200,
                            1,
                            id <= 12 ? 1 : 2));
            eligible.add(id);
        }
        var fleet = List.of(new TripOptimizer.Rider(1, now, 0, 3, eligible, 0));
        var selected = optimizer.selectCandidates(pool, fleet, matrix, now, Set.of());
        assertThat(selected.selected()).hasSizeLessThanOrEqualTo(12);
        assertThat(selected.plan().trips())
                .singleElement()
                .satisfies(
                        t ->
                                assertThat(t.stops())
                                        .extracting(TripOptimizer.Stop::orderId)
                                        .containsExactlyInAnyOrder(13L, 14L, 15L));
    }

    @Test
    void exchangesSharedStopToUnlockLargerFleetPlan() {
        var matrix =
                new TripOptimizer.Matrix(
                        new long[][] {
                            {0, 120, 120, 400},
                            {120, 0, 240, 500},
                            {120, 240, 0, 280},
                            {400, 500, 280, 0}
                        },
                        new long[][] {
                            {0, 600, 600, 2000},
                            {600, 0, 1200, 2500},
                            {600, 1200, 0, 1400},
                            {2000, 2500, 1400, 0}
                        });
        var pool = new ArrayList<TripOptimizer.Order>();
        for (long id = 1; id <= 12; id++)
            pool.add(new TripOptimizer.Order(id, now, now, now + 350, 300, 1, id == 1 ? 1 : 2));
        for (long id = 13; id <= 14; id++)
            pool.add(new TripOptimizer.Order(id, now, now + 850, now + 1200, 300, 1, 3));
        Set<Long> other = new HashSet<>();
        other.add(1L);
        for (long id = 3; id <= 12; id++) other.add(id);
        var fleet =
                List.of(
                        new TripOptimizer.Rider(1, now, 0, 3, Set.of(1L, 2L, 13L, 14L), 0),
                        new TripOptimizer.Rider(2, now, 0, 3, other, 0));
        // The same exchange must survive additional independent work on three/five riders.
        for (int fleetSize : List.of(2, 3, 5)) {
            var orders = new ArrayList<>(pool);
            var riders = new ArrayList<>(fleet);
            for (int i = 3; i <= fleetSize; i++) {
                long id = 12L + i;
                orders.add(new TripOptimizer.Order(id, now, now, now + 1300, 1200, 1, 2));
                riders.add(new TripOptimizer.Rider(i, now, 0, 1, Set.of(id), 0));
            }
            var selection = optimizer.selectCandidates(orders, riders, matrix, now, Set.of());
            assertThat(selection.selected()).hasSizeLessThanOrEqualTo(12);
            assertThat(selection.plan().trips()).hasSize(fleetSize);
            assertThat(
                            selection.plan().trips().stream()
                                    .flatMap(t -> t.stops().stream())
                                    .map(TripOptimizer.Stop::orderId)
                                    .toList())
                    .hasSize(fleetSize + 2)
                    .doesNotHaveDuplicates();
            assertThat(
                            selection.plan().trips().stream()
                                    .filter(t -> t.riderId() == 1)
                                    .findFirst()
                                    .orElseThrow()
                                    .stops())
                    .extracting(TripOptimizer.Stop::orderId)
                    .containsExactly(1L, 13L, 14L);
        }
    }
}
