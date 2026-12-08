package com.gokulsweets.restaurant.order.acceptance;

import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Exposes the existing acceptance queue to branch-scoped staff devices. */
@RestController
@RequiredArgsConstructor
public class StaffDeviceOrderQueueController {

    private final OrderAcceptance acceptance;

    /**
     * Returns the same queue as the order desk for the device's assigned branch. A web session
     * cookie cannot authorize this read.
     *
     * @param bearer staff device Authorization header
     * @return private, non-cacheable branch queue
     */
    @GetMapping("/api/mobile/v1/staff/order-acceptance")
    public ResponseEntity<OrderAcceptance.DeviceQueue> queue(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started =
                MethodTiming.start(StaffDeviceOrderQueueController.class, "queue(String)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(acceptance.deviceQueue(bearer));
        } finally {
            MethodTiming.finish(started, StaffDeviceOrderQueueController.class, "queue(String)");
        }
    }
}
