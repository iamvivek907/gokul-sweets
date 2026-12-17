package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Branch delivery exception and recovery endpoints for staff. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/admin/branches/{branch}/delivery-dispatch/operations")
public class DeliveryOperationsController {
    private final DeliveryOperations operations;

    /** Reads a no-store snapshot with ageing, owner and audit information. */
    @GetMapping
    public ResponseEntity<DeliveryOperations.Snapshot> snapshot(@PathVariable long branch) {
        final long started =
                MethodTiming.start(DeliveryOperationsController.class, "snapshot(long)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(operations.snapshot(branch));
        } finally {
            MethodTiming.finish(started, DeliveryOperationsController.class, "snapshot(long)");
        }
    }

    /** Searches the full returned-parcel queue without exposing another branch. */
    @GetMapping("/expired-returns")
    public ResponseEntity<DeliveryOperations.ExpiredReturns> expiredReturns(
            @PathVariable long branch,
            @RequestParam(defaultValue = "") String query,
            @RequestParam(defaultValue = "0") long after) {
        final long started =
                MethodTiming.start(
                        DeliveryOperationsController.class, "expiredReturns(long,String,long)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(operations.expiredReturns(branch, query, after));
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryOperationsController.class,
                    "expiredReturns(long,String,long)");
        }
    }

    /** Changes new delivery checkout availability for one branch. */
    @PutMapping("/checkout")
    public ResponseEntity<Void> pause(
            @PathVariable long branch, @RequestBody DeliveryOperations.Pause input) {
        final long started =
                MethodTiming.start(
                        DeliveryOperationsController.class, "pause(long,DeliveryOperations.Pause)");
        try {
            operations.changePause(branch, input);
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryOperationsController.class,
                    "pause(long,DeliveryOperations.Pause)");
        }
    }

    /** Supervisor or kitchen reason for preparing a returned parcel afresh. */
    public record Preparation(String reason) {}

    /** Sends an aged returned parcel back through the kitchen workflow. */
    @PutMapping("/orders/{order}/reprepare")
    public ResponseEntity<Void> reprepare(
            @PathVariable long branch, @PathVariable long order, @RequestBody Preparation input) {
        final long started =
                MethodTiming.start(
                        DeliveryOperationsController.class, "reprepare(long,long,Preparation)");
        try {
            operations.reprepare(branch, order, input.reason());
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryOperationsController.class,
                    "reprepare(long,long,Preparation)");
        }
    }

    /** Records the manually verified state of an external partner booking. */
    @PutMapping("/orders/{order}/partner")
    public ResponseEntity<DeliveryOperations.Booking> booking(
            @PathVariable long branch,
            @PathVariable long order,
            @RequestBody DeliveryOperations.BookingCommand input) {
        final long started =
                MethodTiming.start(
                        DeliveryOperationsController.class,
                        "booking(long,long,DeliveryOperations.BookingCommand)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(operations.recordBooking(branch, order, input));
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryOperationsController.class,
                    "booking(long,long,DeliveryOperations.BookingCommand)");
        }
    }
}
