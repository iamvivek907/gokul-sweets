package com.gokulsweets.restaurant.delivery.topology;

import com.gokulsweets.restaurant.observability.MethodTiming;

import jakarta.annotation.PreDestroy;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Uses a dedicated worker so slow routing cannot delay operational timers or hold a transaction.
 */
@Component
@RequiredArgsConstructor
public class ZoneGenerationWorker {
    private final RoadTopologySettings settings;
    private final ZoneGenerationService service;
    private final TopologyRouting routing;
    private final AtomicBoolean running = new AtomicBoolean();
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();

    @Value("${gokul.delivery.topology.worker-enabled:true}")
    private boolean workerEnabled;

    /**
     * Changes to the branch directory are discovered without adding obligations to branch writes.
     */
    @Scheduled(fixedDelayString = "${gokul.delivery.topology.scan-ms:15000}")
    public void schedule() {
        long started = MethodTiming.start(ZoneGenerationWorker.class, "schedule()");
        try {
            if (!workerEnabled || !settings.ready() || !running.compareAndSet(false, true)) return;
            worker.execute(
                    () -> {
                        try {
                            service.observe();
                            var job = service.claim();
                            if (job != null) generate(job);
                        } finally {
                            running.set(false);
                        }
                    });
        } finally {
            MethodTiming.finish(started, ZoneGenerationWorker.class, "schedule()");
        }
    }

    /** Both directions must qualify before a route-based pairing is verified. */
    private void generate(ZoneGenerationService.Job job) {
        long started =
                MethodTiming.start(
                        ZoneGenerationWorker.class, "generate(ZoneGenerationService.Job)");
        try {
            if (job.origin() == null) {
                service.finish(job, Map.of(), List.of());
                return;
            }
            Map<Integer, String> contours = routing.contours(job.origin());
            List<ZoneGenerationService.Pair> pairs = new ArrayList<>();
            for (var neighbor : service.neighbors(job)) {
                var outbound =
                        contours.isEmpty()
                                ? null
                                : routing.route(job.origin(), neighbor.origin()).orElse(null);
                var inbound =
                        outbound == null
                                ? null
                                : routing.route(neighbor.origin(), job.origin()).orElse(null);
                pairs.add(
                        new ZoneGenerationService.Pair(
                                neighbor,
                                inbound == null
                                        ? null
                                        : Math.max(outbound.metres(), inbound.metres()),
                                inbound == null
                                        ? null
                                        : Math.max(outbound.seconds(), inbound.seconds())));
            }
            try {
                service.finish(job, contours, pairs);
            } catch (RuntimeException invalidContours) {
                try {
                    service.finish(job, Map.of(), pairs);
                } catch (RuntimeException unavailable) {
                    service.defer(job);
                }
            }
        } finally {
            MethodTiming.finish(
                    started, ZoneGenerationWorker.class, "generate(ZoneGenerationService.Job)");
        }
    }

    /** Interrupts in-flight routing when the application shuts down. */
    @PreDestroy
    public void stop() {
        long started = MethodTiming.start(ZoneGenerationWorker.class, "stop()");
        try {
            worker.shutdownNow();
        } finally {
            MethodTiming.finish(started, ZoneGenerationWorker.class, "stop()");
        }
    }
}
