package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;

import org.springframework.stereotype.Component;

import java.util.*;

/** Enumerates feasible delivery sequences then solves the fleet-wide disjoint trip assignment. */
@Component
public class TripOptimizer {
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
    private record Solution(List<Trip> trips, double cost) {}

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
            Map<Integer, Solution> solutions = new HashMap<>();
            solutions.put(0, new Solution(List.of(), 0));
            int count = 0;
            for (var rider : riders) {
                Map<Integer, Trip> candidates = new HashMap<>();
                enumerate(orders, rider, matrix, now, 0, new ArrayList<>(), candidates);
                count += candidates.size();
                Map<Integer, Solution> next = new HashMap<>(solutions);
                for (var existing : solutions.entrySet())
                    for (var candidate : candidates.entrySet()) {
                        if ((existing.getKey() & candidate.getKey()) != 0) continue;
                        int mask = existing.getKey() | candidate.getKey();
                        double cost = existing.getValue().cost() + candidate.getValue().cost();
                        var previous = next.get(mask);
                        if (previous == null || cost < previous.cost() - 0.000001) {
                            var trips = new ArrayList<>(existing.getValue().trips());
                            trips.add(candidate.getValue());
                            next.put(mask, new Solution(List.copyOf(trips), cost));
                        }
                    }
                solutions = next;
            }
            int required = 0;
            for (int i = 0; i < orders.size(); i++)
                if (mandatory.contains(orders.get(i).id())) required |= 1 << i;
            if (Integer.bitCount(required) != mandatory.size())
                return new Plan(List.of(), orders.stream().map(Order::id).toList(), count);
            int best = -1;
            for (int mask : solutions.keySet()) {
                if ((mask & required) != required) continue;
                if (best < 0
                        || Integer.bitCount(mask) > Integer.bitCount(best)
                        || (Integer.bitCount(mask) == Integer.bitCount(best)
                                && (urgency(orders, mask) > urgency(orders, best)
                                        || (urgency(orders, mask) == urgency(orders, best)
                                                && (solutions.get(mask).cost()
                                                                < solutions.get(best).cost()
                                                                        - 0.000001
                                                        || (Math.abs(
                                                                                solutions
                                                                                                .get(
                                                                                                        mask)
                                                                                                .cost()
                                                                                        - solutions
                                                                                                .get(
                                                                                                        best)
                                                                                                .cost())
                                                                        < 0.000001
                                                                && mask < best)))))) best = mask;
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

    /** Prioritizes serving the earliest deadlines when equal numbers can be delivered. */
    private long urgency(List<Order> orders, int mask) {
        final long started = MethodTiming.start(TripOptimizer.class, "urgency(List<Order>,int)");
        try {
            long priority = 0;
            for (int i = 0; i < orders.size(); i++)
                if ((mask & (1 << i)) != 0) priority += orders.size() - i;
            return priority;
        } finally {
            MethodTiming.finish(started, TripOptimizer.class, "urgency(List<Order>,int)");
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
            if (feasible(target, riders, matrix, now)) return true;
            if (!potentiallyFeasible(target, riders, matrix, now)) return false;
            for (var rider : riders) {
                if (!rider.eligible().contains(target.id())) continue;
                for (var a : pool) {
                    if (a.id() == target.id()
                            || !rider.eligible().contains(a.id())
                            || a.units() + target.units() > rider.capacity()) continue;
                    if (evaluate(List.of(a, target), rider, matrix, now) != null) return true;
                    for (var b : pool) {
                        if (b.id() == target.id()
                                || b.id() == a.id()
                                || !rider.eligible().contains(b.id())
                                || a.units() + b.units() + target.units() > rider.capacity())
                            continue;
                        if (evaluate(List.of(a, b, target), rider, matrix, now) != null)
                            return true;
                    }
                }
            }
            return false;
        } finally {
            MethodTiming.finish(
                    started,
                    TripOptimizer.class,
                    "groupFeasible(Order,List<Order>,List<Rider>,Matrix,long)");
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
                            + 120;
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
            double cost =
                    payout
                            + customerWait * 0.12
                            + Math.min(Math.max(rider.recentPayoutEstimate(), 0), 1000) * 0.005;
            return new Trip(rider.id(), List.copyOf(stops), depart, eta, distance, cost, payout);
        } finally {
            MethodTiming.finish(
                    started, TripOptimizer.class, "evaluate(List<Order>,Rider,Matrix,long)");
        }
    }
}
