package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;

import java.time.LocalDateTime;
import java.util.List;

/** Computes an order-specific delivery promise without changing the reserved capacity window. */
final class DeliveryTiming {
    private DeliveryTiming() {}

    /** Continuous interval during which every product and its dependencies are available. */
    record Interval(LocalDateTime start, LocalDateTime end) {}

    /** Stable service bounds, advisory earliest arrival, and the preparation/transit split. */
    record Plan(
            LocalDateTime start,
            LocalDateTime end,
            LocalDateTime earliest,
            long preparationSeconds,
            long transitSeconds) {}

    /** Finds the first feasible interval, or the interval containing a requested arrival. */
    static Plan select(
            Interval capacity,
            List<Interval> service,
            LocalDateTime payableFrom,
            LocalDateTime stockArrival,
            long preparationSeconds,
            long transitSeconds,
            LocalDateTime preference) {
        long started =
                MethodTiming.start(
                        DeliveryTiming.class,
                        "select(Interval,List<Interval>,LocalDateTime,LocalDateTime,long,long,LocalDateTime)");
        try {
            long total = Math.addExact(preparationSeconds, transitSeconds);
            for (var period : service) {
                // Preparation, handling and arrival must fit within common product service hours.
                var start = period.start().plusSeconds(total);
                if (start.isBefore(capacity.start())) start = capacity.start();
                var end = period.end().isBefore(capacity.end()) ? period.end() : capacity.end();
                var earliest = payableFrom.plusSeconds(total);
                if (earliest.isBefore(start)) earliest = start;
                if (stockArrival != null && earliest.isBefore(stockArrival))
                    earliest = stockArrival;
                if (earliest.getNano() != 0) earliest = earliest.withNano(0).plusSeconds(1);
                if (!earliest.isBefore(end)) continue;
                if (preference != null
                        && (preference.isBefore(earliest) || !preference.isBefore(end))) continue;
                return new Plan(start, end, earliest, preparationSeconds, transitSeconds);
            }
            return null;
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryTiming.class,
                    "select(Interval,List<Interval>,LocalDateTime,LocalDateTime,long,long,LocalDateTime)");
        }
    }
}
