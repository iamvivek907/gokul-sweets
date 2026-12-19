package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;

import org.springframework.stereotype.Component;

import java.util.*;

/** Enumerates feasible delivery sequences then solves the fleet-wide disjoint trip assignment. */
@Component
public class TripOptimizer {
    /** Time required at the branch after rider arrival before departure. */
    public static final long PICKUP_BUFFER_SECONDS = 120;

    @org.springframework.beans.factory.annotation.Value("${gokul.delivery.trips.base-payout:15}")
    private double basePayout = 15;

    @org.springframework.beans.factory.annotation.Value("${gokul.delivery.trips.per-stop-payout:5}")
    private double perStopPayout = 5;

    @org.springframework.beans.factory.annotation.Value("${gokul.delivery.trips.per-km-payout:3}")
    private double perKmPayout = 3;

    @org.springframework.beans.factory.annotation.Value(
            "${gokul.delivery.trips.wait-per-minute:0.35}")
    private double waitPerMinute = 0.35;

    /** Times are UTC epoch seconds. Capacity is measured in package units. */
    public record Order(
            long id,
            long ready,
            long earliest,
            long deadline,
            long holdSeconds,
            int units,
            int point) {
        /** Compatibility constructor for immediate-delivery fixtures. */
        public Order(long id, long ready, long deadline, long holdSeconds, int units, int point) {
            this(id, ready, ready, deadline, holdSeconds, units, point);
        }
    }

    /** Available time and starting position account for a rider's committed trip. */
    public record Rider(
            long id,
            long available,
            int point,
            int capacity,
            Set<Long> eligible,
            double recentPayoutEstimate) {}

    /** Directional conservative travel times and road distances between all points. */
    public record Matrix(long[][] seconds, long[][] metres) {}

    /** One sequenced delivery. */
    public record Stop(long orderId, long eta) {}

    /** One feasible trip returning to the branch. */
    public record Trip(
            long riderId,
            List<Stop> stops,
            long departure,
            long returnAt,
            long metres,
            double cost,
            double payout) {}

    /** Selected trips and unserved orders; optimal over the bounded supplied candidates. */
    public record Plan(List<Trip> trips, List<Long> unserved, int candidates) {}

    /** Internal immutable planning state. */
    private record Solution(
            List<Trip> trips, double cost, double recentPayout, int forecastRiders) {}

    /** Solves all disjoint feasible groups for at most twelve orders and a bounded fleet. */
    public Plan optimize(List<Order> orders, List<Rider> riders, Matrix matrix, long now) {
        final long started =
                MethodTiming.start(
                        TripOptimizer.class, "optimize(List<Order>,List<Rider>,Matrix,long)");
        try {
            return optimize(orders, riders, matrix, now, Set.of());
        } finally {
            MethodTiming.finish(
                    started, TripOptimizer.class, "optimize(List<Order>,List<Rider>,Matrix,long)");
        }
    }

    /**
     * Solves the fleet snapshot with mandatory previously committed orders for a replacement offer.
     */
    public Plan optimize(
            List<Order> orders, List<Rider> riders, Matrix matrix, long now, Set<Long> mandatory) {
        final long started =
                MethodTiming.start(
                        TripOptimizer.class,
                        "optimize(List<Order>,List<Rider>,Matrix,long,Set<Long>)");
        try {
            if (orders.size() > 12 || riders.size() > 20)
                throw new IllegalArgumentException("Planning horizon exceeds configured bound.");
            orders = pickupPriority(orders, matrix);
            Map<Integer, Solution> solutions = new TreeMap<>();
            solutions.put(0, new Solution(List.of(), 0, 0, 0));
            int count = 0;
            for (var rider : riders.stream().sorted(Comparator.comparingLong(Rider::id)).toList()) {
                Map<Integer, Trip> candidates = new TreeMap<>();
                enumerate(orders, rider, matrix, now, 0, new ArrayList<>(), candidates);
                count += candidates.size();
                Map<Integer, Solution> next = new TreeMap<>(solutions);
                for (var existing : solutions.entrySet())
                    for (var candidate : candidates.entrySet()) {
                        if ((existing.getKey() & candidate.getKey()) != 0) continue;
                        int mask = existing.getKey() | candidate.getKey();
                        var prior = existing.getValue();
                        double cost = prior.cost() + candidate.getValue().cost();
                        double recentPayout =
                                prior.recentPayout() + Math.max(0, rider.recentPayoutEstimate());
                        int forecastRiders =
                                prior.forecastRiders() + (rider.available() > now ? 1 : 0);
                        var previous = next.get(mask);
                        if (previous == null
                                || cost < previous.cost() - 0.000001
                                || (Math.abs(cost - previous.cost()) < 0.000001
                                        && (recentPayout < previous.recentPayout()
                                                || (recentPayout == previous.recentPayout()
                                                        && forecastRiders
                                                                < previous.forecastRiders())))) {
                            var trips = new ArrayList<>(prior.trips());
                            trips.add(candidate.getValue());
                            next.put(
                                    mask,
                                    new Solution(
                                            List.copyOf(trips),
                                            cost,
                                            recentPayout,
                                            forecastRiders));
                        }
                    }
                solutions = next;
            }
            int required = 0;
            for (int i = 0; i < orders.size(); i++)
                if (mandatory.contains(orders.get(i).id())) required |= 1 << i;
            if (Integer.bitCount(required) != mandatory.size())
                return new Plan(List.of(), orders.stream().map(Order::id).toList(), count);
            var priorityGroups = pickupGroups(orders, matrix);
            int best = -1;
            for (int mask : solutions.keySet()) {
                if ((mask & required) != required) continue;
                if (best < 0 || preferred(mask, best, priorityGroups, solutions)) best = mask;
            }
            if (best < 0)
                return new Plan(List.of(), orders.stream().map(Order::id).toList(), count);
            List<Long> unserved = new ArrayList<>();
            for (int i = 0; i < orders.size(); i++)
                if ((best & (1 << i)) == 0) unserved.add(orders.get(i).id());
            return new Plan(solutions.get(best).trips(), List.copyOf(unserved), count);
        } finally {
            MethodTiming.finish(
                    started,
                    TripOptimizer.class,
                    "optimize(List<Order>,List<Rider>,Matrix,long,Set<Long>)");
        }
    }

    /** Compares feasible plans by coverage, pickup urgency, cost, fairness and stable order. */
    private boolean preferred(
            int candidate,
            int current,
            List<Integer> priorityGroups,
            Map<Integer, Solution> plans) {
        final long started =
                MethodTiming.start(
                        TripOptimizer.class,
                        "preferred(int,int,List<Integer>,Map<Integer,Solution>)");
        try {
            int coverage = Integer.bitCount(candidate) - Integer.bitCount(current);
            if (coverage != 0) return coverage > 0;
            for (int group : priorityGroups) {
                int urgency =
                        Integer.bitCount(candidate & group) - Integer.bitCount(current & group);
                if (urgency != 0) return urgency > 0;
            }
            Solution next = plans.get(candidate);
            Solution best = plans.get(current);
            double cost = next.cost() - best.cost();
            if (Math.abs(cost) >= 0.000001) return cost < 0;
            int fairness = Double.compare(next.recentPayout(), best.recentPayout());
            if (fairness != 0) return fairness < 0;
            if (next.forecastRiders() != best.forecastRiders())
                return next.forecastRiders() < best.forecastRiders();
            return (candidate & Integer.lowestOneBit(candidate ^ current)) != 0;
        } finally {
            MethodTiming.finish(
                    started,
                    TripOptimizer.class,
                    "preferred(int,int,List<Integer>,Map<Integer,Solution>)");
        }
    }

    /** Groups equally urgent orders so their IDs cannot take precedence over plan cost. */
    private List<Integer> pickupGroups(List<Order> orders, Matrix matrix) {
        final long started =
                MethodTiming.start(TripOptimizer.class, "pickupGroups(List<Order>,Matrix)");
        try {
            var groups = new ArrayList<Integer>();
            int mask = 0;
            long cutoff = 0;
            long deadline = 0;
            for (int i = 0; i < orders.size(); i++) {
                var order = orders.get(i);
                long nextCutoff = pickupCutoff(order, matrix);
                if (mask != 0 && (nextCutoff != cutoff || order.deadline() != deadline)) {
                    groups.add(mask);
                    mask = 0;
                }
                mask |= 1 << i;
                cutoff = nextCutoff;
                deadline = order.deadline();
            }
            if (mask != 0) groups.add(mask);
            return groups;
        } finally {
            MethodTiming.finish(started, TripOptimizer.class, "pickupGroups(List<Order>,Matrix)");
        }
    }

    /**
     * Ranks orders by their safe pickup cutoff. The direct trip estimates urgency only, since each
     * actual route must independently satisfy holding limits and every delivery window.
     */
    private List<Order> pickupPriority(List<Order> orders, Matrix matrix) {
        final long started =
                MethodTiming.start(TripOptimizer.class, "pickupPriority(List<Order>,Matrix)");
        try {
            return orders.stream()
                    .sorted(
                            Comparator.comparingLong((Order o) -> pickupCutoff(o, matrix))
                                    .thenComparingLong(Order::deadline)
                                    .thenComparingLong(Order::id))
                    .toList();
        } finally {
            MethodTiming.finish(started, TripOptimizer.class, "pickupPriority(List<Order>,Matrix)");
        }
    }

    /**
     * Estimates the latest departure that respects both holding and the direct delivery promise.
     */
    private long pickupCutoff(Order order, Matrix matrix) {
        final long started = MethodTiming.start(TripOptimizer.class, "pickupCutoff(Order,Matrix)");
        try {
            return Math.min(
                    order.ready() + order.holdSeconds(),
                    order.deadline() - Math.max(0, matrix.seconds()[0][order.point()]) - 90);
        } finally {
            MethodTiming.finish(started, TripOptimizer.class, "pickupCutoff(Order,Matrix)");
        }
    }

    /**
     * Enumerates all order sequences up to three stops; preserves the cheapest sequence per subset.
     */
    private void enumerate(
            List<Order> orders,
            Rider rider,
            Matrix matrix,
            long now,
            int mask,
            List<Order> sequence,
            Map<Integer, Trip> candidates) {
        final long started =
                MethodTiming.start(
                        TripOptimizer.class,
                        "enumerate(List<Order>,Rider,Matrix,long,int,List<Order>,Map<Integer,Trip>)");
        try {
            if (!sequence.isEmpty()) {
                Trip trip = evaluate(sequence, rider, matrix, now);
                if (trip != null) {
                    Trip previous = candidates.get(mask);
                    if (previous == null || trip.cost() < previous.cost() - 0.000001)
                        candidates.put(mask, trip);
                }
            }
            if (sequence.size() == 3) return;
            for (int i = 0; i < orders.size(); i++) {
                var order = orders.get(i);
                if ((mask & (1 << i)) != 0 || !rider.eligible().contains(order.id())) continue;
                sequence.add(order);
                enumerate(orders, rider, matrix, now, mask | (1 << i), sequence, candidates);
                sequence.removeLast();
            }
        } finally {
            MethodTiming.finish(
                    started,
                    TripOptimizer.class,
                    "enumerate(List<Order>,Rider,Matrix,long,int,List<Order>,Map<Integer,Trip>)");
        }
    }

    /** Screens single-stop feasibility before the bounded combinatorial search. */
    public boolean feasible(Order order, List<Rider> riders, Matrix matrix, long now) {
        final long started =
                MethodTiming.start(TripOptimizer.class, "feasible(Order,List<Rider>,Matrix,long)");
        try {
            return riders.stream()
                    .anyMatch(
                            r ->
                                    r.eligible().contains(order.id())
                                            && evaluate(List.of(order), r, matrix, now) != null);
        } finally {
            MethodTiming.finish(
                    started, TripOptimizer.class, "feasible(Order,List<Rider>,Matrix,long)");
        }
    }

    /**
     * Conservative candidate filter: ignore the earliest window because preceding stops can absorb
     * waiting.
     */
    public boolean potentiallyFeasible(Order order, List<Rider> riders, Matrix matrix, long now) {
        final long started =
                MethodTiming.start(
                        TripOptimizer.class, "potentiallyFeasible(Order,List<Rider>,Matrix,long)");
        try {
            return feasible(
                    new Order(
                            order.id(),
                            order.ready(),
                            order.ready(),
                            order.deadline(),
                            order.holdSeconds(),
                            order.units(),
                            order.point()),
                    riders,
                    matrix,
                    now);
        } finally {
            MethodTiming.finish(
                    started,
                    TripOptimizer.class,
                    "potentiallyFeasible(Order,List<Rider>,Matrix,long)");
        }
    }

    /**
     * Tests singleton or a feasible prefix of at most two other stops before the target. A
     * following stop cannot make an otherwise impossible prefix feasible. This avoids dropping
     * orders whose delivery-window start is reachable only after a preceding delivery.
     */
    public boolean groupFeasible(
            Order target, List<Order> pool, List<Rider> riders, Matrix matrix, long now) {
        final long started =
                MethodTiming.start(
                        TripOptimizer.class,
                        "groupFeasible(Order,List<Order>,List<Rider>,Matrix,long)");
        try {
            return !witness(target, pool, riders, matrix, now, Set.of(), 3, Set.of(), false)
                    .isEmpty();
        } finally {
            MethodTiming.finish(
                    started,
                    TripOptimizer.class,
                    "groupFeasible(Order,List<Order>,List<Rider>,Matrix,long)");
        }
    }

    /** Bounded exact-planner input and all individually group-feasible orders in the horizon. */
    public record CandidateSelection(List<Order> selected, Set<Long> feasibleIds, Plan plan) {}

    /**
     * Retains complete feasible route witnesses rather than independently truncating their stops.
     * Input is ordered by urgency (committed stops first). Revision witnesses reserve space for all
     * committed orders together before unrelated candidates can consume the twelve slots.
     */
    public CandidateSelection selectCandidates(
            List<Order> pool, List<Rider> riders, Matrix matrix, long now, Set<Long> mandatory) {
        final long started =
                MethodTiming.start(
                        TripOptimizer.class,
                        "selectCandidates(List<Order>,List<Rider>,Matrix,long,Set<Long>)");
        try {
            pool = pickupPriority(pool, matrix);
            Set<Long> selected = new LinkedHashSet<>(mandatory);
            Set<Long> viable = new HashSet<>(mandatory);
            if (!mandatory.isEmpty() && mandatory.size() < 3) {
                for (var target : pool) {
                    var group =
                            witness(
                                    target,
                                    pool,
                                    riders,
                                    matrix,
                                    now,
                                    selected,
                                    12 - selected.size(),
                                    mandatory,
                                    true);
                    if (!group.isEmpty()) {
                        group.forEach(
                                o -> {
                                    selected.add(o.id());
                                    viable.add(o.id());
                                });
                        break;
                    }
                }
            }
            for (var target : pool) {
                if (viable.contains(target.id())) continue;
                int remaining = 12 - selected.size();
                if (remaining > 0) {
                    // Prefer reusing existing stops, but never discard an entire feasible group
                    // merely because one of its dependencies sorts later in the deadline queue.
                    var preferred = new ArrayList<>(pool);
                    preferred.sort(Comparator.comparing(o -> !selected.contains(o.id())));
                    var group =
                            witness(
                                    target, preferred, riders, matrix, now, selected, remaining,
                                    Set.of(), false);
                    if (!group.isEmpty()) {
                        group.forEach(
                                o -> {
                                    selected.add(o.id());
                                    viable.add(o.id());
                                });
                        continue;
                    }
                }
                if (groupFeasible(target, pool, riders, matrix, now)) viable.add(target.id());
            }
            var shortlist = pool.stream().filter(o -> selected.contains(o.id())).toList();
            var baseline = optimize(shortlist, riders, matrix, now, mandatory);
            int fleetLimit =
                    Math.min(
                            12,
                            riders.stream()
                                    .mapToInt(r -> Math.max(0, Math.min(3, r.capacity())))
                                    .sum());
            if (mandatory.isEmpty()
                    && viable.size() > shortlist.size()
                    && baseline.trips().stream().mapToInt(t -> t.stops().size()).sum()
                            < fleetLimit) {
                var augmented =
                        augmentFleet(pool, riders, matrix, now, shortlist, viable, baseline);
                if (augmented.plan().trips().stream().mapToInt(t -> t.stops().size()).sum()
                        >= fleetLimit) return augmented;
                var exchanged =
                        exchangeFleet(pool, riders, matrix, now, shortlist, viable, baseline);
                return exchanged.plan().trips().stream().mapToInt(t -> t.stops().size()).sum()
                                > augmented.plan().trips().stream()
                                        .mapToInt(t -> t.stops().size())
                                        .sum()
                        ? exchanged
                        : augmented;
            }
            return new CandidateSelection(shortlist, Set.copyOf(viable), baseline);
        } finally {
            MethodTiming.finish(
                    started,
                    TripOptimizer.class,
                    "selectCandidates(List<Order>,List<Rider>,Matrix,long,Set<Long>)");
        }
    }

    /**
     * Reclaims unused shortlist slots without dropping any order in the original feasible plan.
     * Reserve a complete disjoint route for idle riders, then try expansions across the fleet.
     * Accept the alternative exact plan only when it serves more orders; the deadline-first
     * shortlist remains the baseline on ties. Both exact solves remain bounded to twelve stops.
     */
    private CandidateSelection augmentFleet(
            List<Order> pool,
            List<Rider> riders,
            Matrix matrix,
            long now,
            List<Order> shortlist,
            Set<Long> viable,
            Plan baseline) {
        final long started =
                MethodTiming.start(
                        TripOptimizer.class,
                        "augmentFleet(List<Order>,List<Rider>,Matrix,long,List<Order>,Set<Long>,Plan)");
        try {
            Map<Long, Order> byId = new HashMap<>();
            pool.forEach(o -> byId.put(o.id(), o));
            Map<Long, List<Order>> routes = new LinkedHashMap<>();
            Set<Long> committed = new HashSet<>();
            for (var trip : baseline.trips()) {
                var stops = trip.stops().stream().map(s -> byId.get(s.orderId())).toList();
                routes.put(trip.riderId(), stops);
                stops.forEach(o -> committed.add(o.id()));
            }
            int originalCount = committed.size();
            // Riders with fewer eligibility options pick first to reduce competition for scarce
            // orders. The exact solver can still exchange these provisional groups afterwards.
            var orderedRiders =
                    riders.stream()
                            .sorted(
                                    Comparator.comparingLong(
                                                    (Rider r) ->
                                                            pool.stream()
                                                                    .filter(
                                                                            o ->
                                                                                    viable.contains(
                                                                                                    o
                                                                                                            .id())
                                                                                            && r.eligible()
                                                                                                    .contains(
                                                                                                            o
                                                                                                                    .id()))
                                                                    .count())
                                            .thenComparingLong(Rider::id))
                            .toList();
            for (var rider : orderedRiders) {
                if (committed.size() == 12) break;
                if (routes.containsKey(rider.id())) continue;
                var free =
                        pool.stream()
                                .filter(
                                        o ->
                                                viable.contains(o.id())
                                                        && !committed.contains(o.id())
                                                        && rider.eligible().contains(o.id()))
                                .toList();
                for (var target : free) {
                    var group =
                            witness(
                                    target,
                                    free,
                                    List.of(rider),
                                    matrix,
                                    now,
                                    Set.of(),
                                    12 - committed.size(),
                                    Set.of(),
                                    false);
                    if (group.isEmpty()) continue;
                    routes.put(rider.id(), group);
                    group.forEach(o -> committed.add(o.id()));
                    break;
                }
            }
            // Use remaining room for compatible extra stops, in global deadline order.
            for (var target : pool) {
                if (committed.size() == 12) break;
                if (!viable.contains(target.id()) || committed.contains(target.id())) continue;
                for (var rider : orderedRiders) {
                    var route = routes.get(rider.id());
                    if (route == null
                            || route.size() == 3
                            || !rider.eligible().contains(target.id())) continue;
                    var group = new ArrayList<>(route);
                    group.add(target);
                    Map<Integer, Trip> permutations = new HashMap<>();
                    enumerate(group, rider, matrix, now, 0, new ArrayList<>(), permutations);
                    var expanded = permutations.get((1 << group.size()) - 1);
                    if (expanded == null) continue;
                    routes.put(
                            rider.id(),
                            expanded.stops().stream().map(s -> byId.get(s.orderId())).toList());
                    committed.add(target.id());
                    break;
                }
            }
            // A route for an idle rider can share a stop with the provisional baseline (for
            // example, its only feasible first stop was assigned to another rider). Include
            // that complete witness as candidates, not as another simultaneous reservation.
            // The exact solve can exchange the shared stop without dropping baseline options.
            for (var rider : orderedRiders) {
                if (committed.size() == 12) break;
                if (routes.containsKey(rider.id())) continue;
                var eligible =
                        new ArrayList<>(
                                pool.stream()
                                        .filter(
                                                o ->
                                                        viable.contains(o.id())
                                                                && rider.eligible()
                                                                        .contains(o.id()))
                                        .toList());
                eligible.sort(Comparator.comparing(o -> !committed.contains(o.id())));
                for (var target : eligible) {
                    if (committed.contains(target.id())) continue;
                    var group =
                            witness(
                                    target,
                                    eligible,
                                    List.of(rider),
                                    matrix,
                                    now,
                                    committed,
                                    12 - committed.size(),
                                    Set.of(),
                                    false);
                    if (group.isEmpty()) continue;
                    group.forEach(o -> committed.add(o.id()));
                    break;
                }
            }
            // An occupied rider may need to exchange the entire provisional route, not
            // merely append a stop. Search complete alternatives with other riders' seeded
            // orders excluded; preserve the baseline IDs for the exact comparison.
            for (var rider : orderedRiders) {
                if (committed.size() == 12) break;
                var route = routes.get(rider.id());
                if (route == null || route.size() >= Math.min(3, rider.capacity())) continue;
                Set<Long> otherRoutes = new HashSet<>();
                routes.forEach(
                        (id, stops) -> {
                            if (id != rider.id()) stops.forEach(o -> otherRoutes.add(o.id()));
                        });
                var eligible =
                        pool.stream()
                                .filter(
                                        o ->
                                                viable.contains(o.id())
                                                        && rider.eligible().contains(o.id())
                                                        && !otherRoutes.contains(o.id()))
                                .toList();
                var alternative =
                        largerRoute(
                                eligible,
                                rider,
                                matrix,
                                now,
                                route.size(),
                                committed,
                                12 - committed.size());
                alternative.forEach(o -> committed.add(o.id()));
            }
            // No new witness: avoid another exact solve.
            if (committed.size() == originalCount)
                return new CandidateSelection(shortlist, Set.copyOf(viable), baseline);
            // Keep spare baseline candidates for the exact solver, not just the greedy seeds.
            for (var order : shortlist) {
                if (committed.size() == 12) break;
                committed.add(order.id());
            }
            var alternative = pool.stream().filter(o -> committed.contains(o.id())).toList();
            var plan = optimize(alternative, riders, matrix, now);
            if (plan.trips().stream().mapToInt(t -> t.stops().size()).sum() > originalCount)
                return new CandidateSelection(alternative, Set.copyOf(viable), plan);
            return new CandidateSelection(shortlist, Set.copyOf(viable), baseline);
        } finally {
            MethodTiming.finish(
                    started,
                    TripOptimizer.class,
                    "augmentFleet(List<Order>,List<Rider>,Matrix,long,List<Order>,Set<Long>,Plan)");
        }
    }

    /**
     * Independently seeds cross-rider route exchanges from the original exact plan. The original
     * served IDs are retained, but provisional ownership is not a constraint: the next exact solve
     * may move any of them to another eligible rider. Retaining spare urgent candidates gives
     * displaced riders replacement work. This is a bounded third solve, not a global optimum over
     * all sixty horizon orders.
     */
    private CandidateSelection exchangeFleet(
            List<Order> pool,
            List<Rider> riders,
            Matrix matrix,
            long now,
            List<Order> shortlist,
            Set<Long> viable,
            Plan baseline) {
        final long started =
                MethodTiming.start(
                        TripOptimizer.class,
                        "exchangeFleet(List<Order>,List<Rider>,Matrix,long,List<Order>,Set<Long>,Plan)");
        try {
            Set<Long> committed = new LinkedHashSet<>();
            Map<Long, Integer> sizes = new HashMap<>();
            for (var trip : baseline.trips()) {
                sizes.put(trip.riderId(), trip.stops().size());
                trip.stops().forEach(stop -> committed.add(stop.orderId()));
            }
            int originalCount = committed.size();
            // Prefer larger groups for under-utilised riders, including routes which share
            // stops with other riders. Full riders can also exchange one of their existing
            // stops for a new order, allowing the exact solve to chain the exchange.
            var ordered =
                    riders.stream()
                            .sorted(
                                    Comparator.comparingInt(
                                                    (Rider rider) ->
                                                            sizes.getOrDefault(rider.id(), 0))
                                            .thenComparingLong(Rider::id))
                            .toList();
            for (var rider : ordered) {
                if (committed.size() == 12) break;
                var eligible =
                        pool.stream()
                                .filter(
                                        o ->
                                                viable.contains(o.id())
                                                        && rider.eligible().contains(o.id()))
                                .toList();
                int size = sizes.getOrDefault(rider.id(), 0);
                var alternative =
                        largerRoute(
                                eligible,
                                rider,
                                matrix,
                                now,
                                Math.max(0, size - (size >= Math.min(3, rider.capacity()) ? 1 : 0)),
                                committed,
                                12 - committed.size());
                if (alternative.isEmpty()) {
                    for (var target : eligible) {
                        if (committed.contains(target.id())) continue;
                        alternative =
                                witness(
                                        target,
                                        eligible,
                                        List.of(rider),
                                        matrix,
                                        now,
                                        committed,
                                        12 - committed.size(),
                                        Set.of(),
                                        false);
                        if (!alternative.isEmpty()) break;
                    }
                }
                alternative.forEach(order -> committed.add(order.id()));
            }
            if (committed.size() == originalCount)
                return new CandidateSelection(shortlist, Set.copyOf(viable), baseline);
            for (var order : shortlist) {
                if (committed.size() == 12) break;
                committed.add(order.id());
            }
            var candidates = pool.stream().filter(o -> committed.contains(o.id())).toList();
            var plan = optimize(candidates, riders, matrix, now);
            return plan.trips().stream().mapToInt(t -> t.stops().size()).sum() > originalCount
                    ? new CandidateSelection(candidates, Set.copyOf(viable), plan)
                    : new CandidateSelection(shortlist, Set.copyOf(viable), baseline);
        } finally {
            MethodTiming.finish(
                    started,
                    TripOptimizer.class,
                    "exchangeFleet(List<Order>,List<Rider>,Matrix,long,List<Order>,Set<Long>,Plan)");
        }
    }

    /**
     * Finds a complete larger witness, including disjoint alternatives. At most three stops and
     * sixty horizon orders; prefer served count before taking the first feasible ordered witness.
     * The final twelve-candidate exact solve still chooses deadlines and cost.
     */
    private List<Order> largerRoute(
            List<Order> pool,
            Rider rider,
            Matrix matrix,
            long now,
            int currentSize,
            Set<Long> selected,
            int room) {
        final long started =
                MethodTiming.start(
                        TripOptimizer.class,
                        "largerRoute(List<Order>,Rider,Matrix,long,int,Set<Long>,int)");
        try {
            for (int size = Math.min(3, rider.capacity());
                    size > Math.max(1, currentSize);
                    size--) {
                for (var a : pool) {
                    for (var b : pool) {
                        if (a.id() == b.id() || a.units() + b.units() > rider.capacity()) continue;
                        if (size == 2) {
                            var pair = List.of(a, b);
                            if ((!selected.contains(a.id()) || !selected.contains(b.id()))
                                    && fits(pair, selected, room, Set.of(), false)
                                    && evaluate(pair, rider, matrix, now) != null) return pair;
                            continue;
                        }
                        for (var c : pool) {
                            if (a.id() == c.id()
                                    || b.id() == c.id()
                                    || a.units() + b.units() + c.units() > rider.capacity())
                                continue;
                            var triple = List.of(a, b, c);
                            if ((!selected.contains(a.id())
                                            || !selected.contains(b.id())
                                            || !selected.contains(c.id()))
                                    && fits(triple, selected, room, Set.of(), false)
                                    && evaluate(triple, rider, matrix, now) != null) return triple;
                        }
                    }
                }
            }
            return List.of();
        } finally {
            MethodTiming.finish(
                    started,
                    TripOptimizer.class,
                    "largerRoute(List<Order>,Rider,Matrix,long,int,Set<Long>,int)");
        }
    }

    /** Finds a real ordered route ending at target, with room for all of its new stops. */
    private List<Order> witness(
            Order target,
            List<Order> pool,
            List<Rider> riders,
            Matrix matrix,
            long now,
            Set<Long> selected,
            int room,
            Set<Long> required,
            boolean expansion) {
        final long started =
                MethodTiming.start(
                        TripOptimizer.class,
                        "witness(Order,List<Order>,List<Rider>,Matrix,long,Set<Long>,int,Set<Long>,boolean)");
        try {
            var single = List.of(target);
            if (fits(single, selected, room, required, expansion)
                    && feasible(target, riders, matrix, now)) return single;
            if (!potentiallyFeasible(target, riders, matrix, now)) return List.of();
            // Prefer a two-stop witness over a three-stop witness, independent of rider order.
            for (int size = 2; size <= 3; size++) {
                if (size < required.size() || (expansion && size == required.size())) continue;
                for (var rider : riders) {
                    if (!rider.eligible().contains(target.id())
                            || !rider.eligible().containsAll(required)) continue;
                    for (var a : pool) {
                        if (a.id() == target.id()
                                || !rider.eligible().contains(a.id())
                                || a.units() + target.units() > rider.capacity()) continue;
                        if (size == 2) {
                            var pair = List.of(a, target);
                            if (fits(pair, selected, room, required, expansion)
                                    && evaluate(pair, rider, matrix, now) != null) return pair;
                            continue;
                        }
                        for (var b : pool) {
                            if (b.id() == target.id()
                                    || b.id() == a.id()
                                    || !rider.eligible().contains(b.id())
                                    || a.units() + b.units() + target.units() > rider.capacity())
                                continue;
                            var triple = List.of(a, b, target);
                            if (fits(triple, selected, room, required, expansion)
                                    && evaluate(triple, rider, matrix, now) != null) return triple;
                        }
                    }
                }
            }
            return List.of();
        } finally {
            MethodTiming.finish(
                    started,
                    TripOptimizer.class,
                    "witness(Order,List<Order>,List<Rider>,Matrix,long,Set<Long>,int,Set<Long>,boolean)");
        }
    }

    /** Checks shortlist space and mandatory membership before evaluating a route. */
    private boolean fits(
            List<Order> group,
            Set<Long> selected,
            int room,
            Set<Long> required,
            boolean expansion) {
        final long started =
                MethodTiming.start(
                        TripOptimizer.class, "fits(List<Order>,Set<Long>,int,Set<Long>,boolean)");
        try {
            if (expansion && group.size() <= required.size()) return false;
            int additions = 0, committed = 0;
            for (var order : group) {
                if (!selected.contains(order.id())) additions++;
                if (required.contains(order.id())) committed++;
            }
            return additions <= room && committed == required.size();
        } finally {
            MethodTiming.finish(
                    started,
                    TripOptimizer.class,
                    "fits(List<Order>,Set<Long>,int,Set<Long>,boolean)");
        }
    }

    /**
     * Evaluates travel, loading, deadlines, holding time, capacity, return and rider opportunity
     * cost.
     */
    private Trip evaluate(List<Order> orders, Rider rider, Matrix matrix, long now) {
        final long started =
                MethodTiming.start(TripOptimizer.class, "evaluate(List<Order>,Rider,Matrix,long)");
        try {
            if (orders.stream().mapToInt(Order::units).sum() > rider.capacity()) return null;
            long toBranch = matrix.seconds()[rider.point()][0];
            long distance = matrix.metres()[rider.point()][0];
            if (toBranch < 0 || distance < 0) return null;
            long arrival = Math.max(now, rider.available()) + toBranch;
            long depart =
                    Math.max(arrival, orders.stream().mapToLong(Order::ready).max().orElse(now))
                            + PICKUP_BUFFER_SECONDS;
            // Choose a departure that respects every stop's earliest arrival without waiting in
            // transit.
            long elapsed = 0;
            int previous = 0;
            for (var order : orders) {
                long leg = matrix.seconds()[previous][order.point()];
                if (leg < 0) return null;
                elapsed += leg + 90;
                depart = Math.max(depart, order.earliest() - elapsed);
                previous = order.point();
            }
            long eta = depart;
            int current = 0;
            var stops = new ArrayList<Stop>();
            double customerWait = 0;
            for (var order : orders) {
                if (depart - order.ready() > order.holdSeconds()) return null;
                long travel = matrix.seconds()[current][order.point()];
                long metres = matrix.metres()[current][order.point()];
                if (travel < 0 || metres < 0) return null;
                eta += travel + 90;
                if (eta < order.earliest() || eta > order.deadline()) return null;
                customerWait += (eta - order.ready()) / 60.0;
                stops.add(new Stop(order.id(), eta));
                distance += metres;
                current = order.point();
            }
            long back = matrix.seconds()[current][0], backMetres = matrix.metres()[current][0];
            if (back < 0 || backMetres < 0) return null;
            eta += back;
            distance += backMetres;
            // Cost coefficients are explicit illustrative dispatch policy, in INR-equivalent units.
            double payout =
                    Math.max(0, basePayout)
                            + orders.size() * Math.max(0, perStopPayout)
                            + distance / 1000.0 * Math.max(0, perKmPayout)
                            + (depart - arrival) / 60.0 * Math.max(0, waitPerMinute);
            double cost = payout + customerWait * 0.12;
            return new Trip(rider.id(), List.copyOf(stops), depart, eta, distance, cost, payout);
        } finally {
            MethodTiming.finish(
                    started, TripOptimizer.class, "evaluate(List<Order>,Rider,Matrix,long)");
        }
    }
}
