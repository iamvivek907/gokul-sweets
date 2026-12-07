package com.gokulsweets.restaurant.order.acceptance;

import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Runs acceptance deadlines independently of browser and device connectivity. */
@ConditionalOnProperty(
        name = "gokul.jobs.background-enabled",
        havingValue = "true",
        matchIfMissing = true)
@Component
@RequiredArgsConstructor
@Slf4j
public class OrderAcceptanceScheduler {

    private final OrderAcceptance acceptance;

    /**
     * Advances each due order in its own transaction so one failure cannot undo other decisions.
     */
    @Scheduled(fixedDelayString = "${gokul.order-acceptance.poll-ms:15000}")
    public void process() {
        final long started = MethodTiming.start(OrderAcceptanceScheduler.class, "process()");
        try {
            for (String number : acceptance.due()) {
                try {
                    acceptance.advance(number);
                } catch (RuntimeException ex) {
                    log.warn("Order acceptance processing failed and will retry.", ex);
                    try {
                        acceptance.defer(number);
                    } catch (RuntimeException deferFailure) {
                        log.warn("Could not postpone acceptance reconciliation.", deferFailure);
                    }
                }
            }
        } finally {
            MethodTiming.finish(started, OrderAcceptanceScheduler.class, "process()");
        }
    }
}
