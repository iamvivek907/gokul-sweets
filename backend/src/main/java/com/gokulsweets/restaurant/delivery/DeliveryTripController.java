package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.enums.OrderStatus;
import com.gokulsweets.restaurant.order.service.AdminOrderWorkflowService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/** Scoped dispatch and mobile trip routes. */
@RestController
@RequiredArgsConstructor
public class DeliveryTripController {
    private final DeliveryTrips trips;
    private final RiderDevices devices;
    private final AdminOrderWorkflowService workflow;
    private final JdbcTemplate jdbc;
    private final RiderTripCompletion completion;
    private final com.gokulsweets.restaurant.security.StaffDeviceSessions staffDevices;

    /** Rider's current foreground coordinate. */
    public record Location(double latitude, double longitude) {}

    /** Rider response to one offer. */
    public record Decision(Boolean accept) {}

    /** Own trip response object for native clients. */
    public record NativeTrips(List<DeliveryTrips.TripView> trips) {}

    /** Returns an optimized preview for the authorized branch. */
    @GetMapping("/api/admin/branches/{branchId}/delivery-dispatch/trips/preview")
    public ResponseEntity<DeliveryTrips.Proposal> preview(@PathVariable long branchId) {
        final long started = MethodTiming.start(DeliveryTripController.class, "preview(long)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(trips.preview(branchId));
        } finally {
            MethodTiming.finish(started, DeliveryTripController.class, "preview(long)");
        }
    }

    /** Creates offers using a fresh optimization and server eligibility checks. */
    @PostMapping("/api/admin/branches/{branchId}/delivery-dispatch/trips/offer")
    public ResponseEntity<List<UUID>> offer(@PathVariable long branchId) {
        final long started = MethodTiming.start(DeliveryTripController.class, "offer(long)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(trips.offer(branchId));
        } finally {
            MethodTiming.finish(started, DeliveryTripController.class, "offer(long)");
        }
    }

    /** Reads the active trip board. */
    @GetMapping("/api/admin/branches/{branchId}/delivery-dispatch/trips")
    public ResponseEntity<List<DeliveryTrips.TripView>> board(@PathVariable long branchId) {
        final long started = MethodTiming.start(DeliveryTripController.class, "board(long)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(trips.board(branchId));
        } finally {
            MethodTiming.finish(started, DeliveryTripController.class, "board(long)");
        }
    }

    /**
     * Confirms pickup of every ready stop using existing staff order transitions in one
     * transaction.
     */
    @PostMapping("/api/admin/branches/{branchId}/delivery-dispatch/trips/{tripId}/dispatch")
    @Transactional
    public ResponseEntity<Void> dispatch(@PathVariable long branchId, @PathVariable UUID tripId) {
        final long started =
                MethodTiming.start(DeliveryTripController.class, "dispatch(long,UUID)");
        try {
            var trip =
                    trips.board(branchId).stream()
                            .filter(t -> t.id().equals(tripId))
                            .findFirst()
                            .orElseThrow(
                                    () ->
                                            new org.springframework.web.server
                                                    .ResponseStatusException(
                                                    org.springframework.http.HttpStatus.NOT_FOUND));
            if (!"ACCEPTED".equals(trip.state()) && !"IN_PROGRESS".equals(trip.state()))
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT);
            var stops =
                    trip.stops().stream()
                            .sorted(
                                    java.util.Comparator.comparingLong(
                                            DeliveryTrips.StopView::orderId))
                            .toList();
            for (var stop : stops)
                jdbc.queryForList(
                        "SELECT id FROM orders WHERE id=? FOR UPDATE", Long.class, stop.orderId());
            if (stops.stream()
                    .anyMatch(
                            stop ->
                                    !List.of("READY_FOR_DELIVERY", "OUT_FOR_DELIVERY", "DELIVERED")
                                            .contains(stop.state())))
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT,
                        "All trip stops must be ready.");
            for (var stop : stops)
                if ("READY_FOR_DELIVERY".equals(stop.state()))
                    workflow.transitionStatus(stop.orderNumber(), OrderStatus.OUT_FOR_DELIVERY);
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(started, DeliveryTripController.class, "dispatch(long,UUID)");
        }
    }

    /** Provides only the caller’s trip offers and active stop sequence. */
    @GetMapping("/api/mobile/v1/rider/trips")
    public ResponseEntity<NativeTrips> rider(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started = MethodTiming.start(DeliveryTripController.class, "rider(String)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(new NativeTrips(trips.riderTrips(bearer)));
        } finally {
            MethodTiming.finish(started, DeliveryTripController.class, "rider(String)");
        }
    }

    /** Resolves the selected offer under the verified rider identity. */
    @PostMapping("/api/mobile/v1/rider/trips/{tripId}/decision")
    public ResponseEntity<Void> decide(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @PathVariable UUID tripId,
            @RequestBody Decision decision) {
        final long started =
                MethodTiming.start(DeliveryTripController.class, "decide(String,UUID,Decision)");
        try {
            if (decision.accept() == null)
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST);
            trips.decide(bearer, tripId, decision.accept());
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(
                    started, DeliveryTripController.class, "decide(String,UUID,Decision)");
        }
    }

    /** Updates approved rider location for matching. */
    @PostMapping("/api/mobile/v1/rider/location")
    public ResponseEntity<Void> location(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @RequestBody Location location) {
        final long started =
                MethodTiming.start(DeliveryTripController.class, "location(String,Location)");
        try {
            devices.location(bearer, location.latitude(), location.longitude());
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(started, DeliveryTripController.class, "location(String,Location)");
        }
    }

    /** Completes a single assigned stop. */
    @PostMapping("/api/mobile/v1/rider/trips/{tripId}/stops/{orderId}/complete")
    public ResponseEntity<Void> complete(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @PathVariable UUID tripId,
            @PathVariable long orderId) {
        final long started =
                MethodTiming.start(DeliveryTripController.class, "complete(String,UUID,long)");
        try {
            completion.complete(bearer, tripId, orderId);
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(
                    started, DeliveryTripController.class, "complete(String,UUID,long)");
        }
    }

    /** Cancels a trip before collection and releases its order reservations. */
    @DeleteMapping("/api/admin/branches/{branchId}/delivery-dispatch/trips/{tripId}")
    public ResponseEntity<Void> cancel(@PathVariable long branchId, @PathVariable UUID tripId) {
        final long started = MethodTiming.start(DeliveryTripController.class, "cancel(long,UUID)");
        try {
            trips.cancel(branchId, tripId);
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(started, DeliveryTripController.class, "cancel(long,UUID)");
        }
    }

    /** Reads minimal grouped pickup details for the verified staff device branch. */
    @GetMapping("/api/mobile/v1/staff/trips")
    public ResponseEntity<NativeTrips> staff(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started = MethodTiming.start(DeliveryTripController.class, "staff(String)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(
                            new NativeTrips(
                                    trips.staffBoard(staffDevices.verify(bearer).branchId())));
        } finally {
            MethodTiming.finish(started, DeliveryTripController.class, "staff(String)");
        }
    }
}
