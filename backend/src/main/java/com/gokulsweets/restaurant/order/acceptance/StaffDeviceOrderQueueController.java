package com.gokulsweets.restaurant.order.acceptance;

import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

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
     * @param scope pending, handled or all for a paged request
     * @return private, non-cacheable branch queue
     */
    @GetMapping("/api/mobile/v1/staff/order-acceptance")
    public ResponseEntity<OrderAcceptance.DeviceQueue> queue(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) String query,
            @RequestParam(required = false) String revision,
            @RequestParam(defaultValue = "all") String scope) {
        final long started =
                MethodTiming.start(
                        StaffDeviceOrderQueueController.class,
                        "queue(String,Integer,String,String,String)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(acceptance.deviceQueue(bearer, page, query, revision, scope));
        } finally {
            MethodTiming.finish(
                    started,
                    StaffDeviceOrderQueueController.class,
                    "queue(String,Integer,String,String,String)");
        }
    }

    /** Returns an individual order's packing and fulfilment details for branch staff. */
    @GetMapping("/api/mobile/v1/staff/order-acceptance/{number}/details")
    public ResponseEntity<OrderAcceptance.DeviceOrder> details(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @PathVariable String number) {
        final long started =
                MethodTiming.start(StaffDeviceOrderQueueController.class, "details(String,String)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(acceptance.deviceOrder(bearer, number));
        } finally {
            MethodTiming.finish(
                    started, StaffDeviceOrderQueueController.class, "details(String,String)");
        }
    }

    /** Reconciles a previously submitted decision for the device's branch. */
    @GetMapping("/api/mobile/v1/staff/order-acceptance/{number}")
    public ResponseEntity<OrderAcceptance.Decision> decision(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @PathVariable String number) {
        final long started =
                MethodTiming.start(
                        StaffDeviceOrderQueueController.class, "decision(String,String)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(acceptance.deviceDecision(bearer, number));
        } finally {
            MethodTiming.finish(
                    started, StaffDeviceOrderQueueController.class, "decision(String,String)");
        }
    }

    /** Submits a branch decision under the device actor with a stable client request key. */
    @PostMapping("/api/mobile/v1/staff/order-acceptance/{number}/decision")
    public ResponseEntity<OrderAcceptance.Decision> decide(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @PathVariable String number,
            @RequestHeader("Idempotency-Key") UUID key,
            @RequestBody OrderAcceptance.Command command) {
        final long started =
                MethodTiming.start(
                        StaffDeviceOrderQueueController.class,
                        "decide(String,String,UUID,OrderAcceptance.Command)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(acceptance.deviceDecide(bearer, number, key, command));
        } finally {
            MethodTiming.finish(
                    started,
                    StaffDeviceOrderQueueController.class,
                    "decide(String,String,UUID,OrderAcceptance.Command)");
        }
    }
}
