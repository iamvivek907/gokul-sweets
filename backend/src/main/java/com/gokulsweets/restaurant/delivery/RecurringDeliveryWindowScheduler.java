package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Periodic generation of recurring delivery windows for the primary application. */
@Component
@RequiredArgsConstructor
@Slf4j
public class RecurringDeliveryWindowScheduler {
    private final RecurringDeliveryWindows recurring;

    @Value("${gokul.jobs.worker-enabled:false}")
    private boolean dedicatedImportWorker;

    /**
     * Generates the rolling schedule for active templates, isolating failures for individual
     * templates.
     */
    @Scheduled(fixedDelayString = "${gokul.delivery.recurring.poll-ms:300000}")
    public void refresh() {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(RecurringDeliveryWindowScheduler.class, "refresh()");
        try {
            if (dedicatedImportWorker) return;
            for (long id : recurring.activeTemplateIds()) {
                try {
                    recurring.materialize(id);
                } catch (RuntimeException failure) {
                    log.warn("Recurring delivery window {} could not be generated", id, failure);
                }
            }
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, RecurringDeliveryWindowScheduler.class, "refresh()");
        }
    }
}
