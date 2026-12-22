package com.gokulsweets.restaurant.delivery;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class RecurringDeliveryWindowScheduler {
    private final RecurringDeliveryWindows recurring;

    @Value("${gokul.jobs.worker-enabled:false}")
    private boolean dedicatedImportWorker;

    @Scheduled(fixedDelayString = "${gokul.delivery.recurring.poll-ms:300000}")
    public void refresh() {
        if (dedicatedImportWorker) return;
        for (long id : recurring.activeTemplateIds()) {
            try {
                recurring.materialize(id);
            } catch (RuntimeException failure) {
                log.warn("Recurring delivery window {} could not be generated", id, failure);
            }
        }
    }
}
