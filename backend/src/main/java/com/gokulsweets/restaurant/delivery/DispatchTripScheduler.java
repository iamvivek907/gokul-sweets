package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;

import jakarta.annotation.PreDestroy;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Runs rolling planning and stale offer recovery off the shared scheduling thread. */
@Component
@RequiredArgsConstructor
public class DispatchTripScheduler {
    private final DeliveryTrips trips;
    private final JdbcTemplate jdbc;

    @Value("${gokul.delivery.trips.auto-enabled:false}")
    private boolean automatic;

    private final AtomicBoolean running = new AtomicBoolean();
    private final ExecutorService worker =
            Executors.newSingleThreadExecutor(
                    r -> {
                        Thread t = new Thread(r, "delivery-trip-planner");
                        t.setDaemon(true);
                        return t;
                    });

    /** Starts one bounded branch scan while the trip feature is enabled. */
    @Scheduled(fixedDelayString = "${gokul.delivery.trips.poll-ms:10000}")
    public void schedule() {
        final long started = MethodTiming.start(DispatchTripScheduler.class, "schedule()");
        try {
            if (!trips.available() || !running.compareAndSet(false, true)) return;
            try {
                worker.execute(
                        () -> {
                            try {
                                trips.expire();
                                for (long branch :
                                        jdbc.queryForList(
                                                "SELECT id FROM branches WHERE active ORDER BY id",
                                                Long.class)) {
                                    for (var trip : trips.pending(branch)) {
                                        try {
                                            trips.release(branch, trip, false);
                                        } catch (RuntimeException changed) {
                                            /* Recheck on the next cycle. */
                                        }
                                    }
                                    try {
                                        trips.refreshRunning(branch);
                                    } catch (RuntimeException unavailable) {
                                        /* Retain last known ETA. */
                                    }
                                    if (automatic) {
                                        try {
                                            trips.offerBranch(branch);
                                        } catch (RuntimeException unavailable) {
                                            /* Operator preview reports unavailable routing or capacity. */
                                        }
                                    }
                                }
                            } finally {
                                running.set(false);
                            }
                        });
            } catch (RejectedExecutionException shutdown) {
                running.set(false);
            }
        } finally {
            MethodTiming.finish(started, DispatchTripScheduler.class, "schedule()");
        }
    }

    /** Stops the planner at application shutdown. */
    @PreDestroy
    public void close() {
        final long started = MethodTiming.start(DispatchTripScheduler.class, "close()");
        try {
            worker.shutdownNow();
        } finally {
            MethodTiming.finish(started, DispatchTripScheduler.class, "close()");
        }
    }
}
