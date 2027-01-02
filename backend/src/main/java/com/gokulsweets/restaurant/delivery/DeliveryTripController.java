package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.service.AdminOrderWorkflowService;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Scoped dispatch and mobile trip routes. */
@RestController
@RequiredArgsConstructor
public class DeliveryTripController {
    private final DeliveryTrips trips;
    private final RiderDevices devices;
    private final AdminOrderWorkflowService workflow;
    private final RiderTripCompletion completion;
    private final DeliveryTripPickupCodes pickupCodes;
    private final com.gokulsweets.restaurant.security.StaffDeviceSessions staffDevices;

    /** Rider's current foreground coordinate. */
    public record Location(
            double latitude, double longitude, long sampledAtMillis, double accuracy) {}

    /** Rider response to one offer. */
    public record Decision(Boolean accept) {}

    /** Own trip response object for native clients. */
    public record NativeTrips(List<DeliveryTrips.TripView> trips) {}

    /** Rider trips and server time for an offer countdown independent of the phone clock. */
    public record RiderTrips(
            List<DeliveryTrips.TripView> trips,
            long serverTimeMillis,
            List<UUID> resolvedNotificationIds) {}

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

    /** A supervisor records the review evidence for the desired branch mode. */
    public record RolloutChange(Boolean automated, String reviewNote, Boolean expectedAutomated) {}

    /** Returns one authorized branch's scheduler mode without changing trips. */
    @GetMapping("/api/admin/branches/{branchId}/delivery-dispatch/trips/rollout")
    public ResponseEntity<DeliveryTrips.OfferRollout> offerRollout(@PathVariable long branchId) {
        long started = MethodTiming.start(DeliveryTripController.class, "offerRollout(long)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(trips.offerRollout(branchId));
        } finally {
            MethodTiming.finish(started, DeliveryTripController.class, "offerRollout(long)");
        }
    }

    /** Activates automation for a reviewed branch or switches it back to shadow. */
    @PutMapping("/api/admin/branches/{branchId}/delivery-dispatch/trips/rollout")
    public ResponseEntity<DeliveryTrips.OfferRollout> changeOfferRollout(
            @PathVariable long branchId, @RequestBody RolloutChange change) {
        long started =
                MethodTiming.start(
                        DeliveryTripController.class, "changeOfferRollout(long,RolloutChange)");
        try {
            if (change.automated() == null)
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST);
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(
                            trips.changeOfferRollout(
                                    branchId,
                                    change.automated(),
                                    change.reviewNote(),
                                    change.expectedAutomated()));
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryTripController.class,
                    "changeOfferRollout(long,RolloutChange)");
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
    @Transactional(
            noRollbackFor =
                    com.gokulsweets.restaurant.order.service.PickupCodeRejectedException.class)
    public ResponseEntity<Void> dispatch(
            @PathVariable long branchId,
            @PathVariable UUID tripId,
            @RequestBody(required = false) DeliveryTrips.PickupManifest manifest) {
        final long started =
                MethodTiming.start(
                        DeliveryTripController.class,
                        "dispatch(long,UUID,DeliveryTrips.PickupManifest)");
        try {
            var stops =
                    trips.lockForDispatch(
                            branchId,
                            tripId,
                            manifest == null
                                    ? new DeliveryTrips.PickupManifest(null, List.of())
                                    : manifest);
            for (var stop : stops) {
                if ("READY_FOR_DELIVERY".equals(stop.state()))
                    workflow.transitionGroupedDispatch(stop.orderNumber(), tripId);
            }
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryTripController.class,
                    "dispatch(long,UUID,DeliveryTrips.PickupManifest)");
        }
    }

    /**
     * Verifies branch staff, the full package manifest and the rider's code before handing over.
     */
    @PostMapping("/api/mobile/v1/staff/trips/{tripId}/dispatch")
    @Transactional(
            noRollbackFor =
                    com.gokulsweets.restaurant.order.service.PickupCodeRejectedException.class)
    public ResponseEntity<Void> staffDispatch(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @PathVariable UUID tripId,
            @RequestBody DeliveryTrips.PickupManifest manifest) {
        final long started =
                MethodTiming.start(
                        DeliveryTripController.class,
                        "staffDispatch(String,UUID,DeliveryTrips.PickupManifest)");
        try {
            var actor =
                    staffDevices.verify(
                            bearer,
                            com.gokulsweets.restaurant.staff.PermissionName
                                    .ORDER_DISPATCH_DELIVERY);
            var stops = trips.lockVerifiedDispatch(actor.branchId(), tripId, manifest);
            for (var stop : stops) {
                workflow.transitionDeviceGroupedDispatch(stop.orderId(), actor.branchId(), tripId);
            }
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryTripController.class,
                    "staffDispatch(String,UUID,DeliveryTrips.PickupManifest)");
        }
    }

    /** Staff checks all package labels and obtains the code to tell the assigned rider. */
    @PostMapping("/api/mobile/v1/staff/trips/{tripId}/pickup-code")
    @Transactional
    public ResponseEntity<DeliveryTripPickupCodes.PickupCode> staffPickupCode(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @PathVariable UUID tripId,
            @RequestBody DeliveryTrips.PickupManifest manifest) {
        final long started =
                MethodTiming.start(
                        DeliveryTripController.class,
                        "staffPickupCode(String,UUID,DeliveryTrips.PickupManifest)");
        try {
            var actor =
                    staffDevices.verify(
                            bearer,
                            com.gokulsweets.restaurant.staff.PermissionName
                                    .ORDER_DISPATCH_DELIVERY);
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(trips.issueStaffPickup(actor.branchId(), tripId, manifest));
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryTripController.class,
                    "staffPickupCode(String,UUID,DeliveryTrips.PickupManifest)");
        }
    }

    /**
     * Staff-issued proof entered by the assigned rider; commits custody and order transitions
     * together.
     */
    @PostMapping("/api/mobile/v1/rider/trips/{tripId}/confirm-pickup")
    @Transactional(
            noRollbackFor =
                    com.gokulsweets.restaurant.order.service.PickupCodeRejectedException.class)
    public ResponseEntity<Void> confirmPickup(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @PathVariable UUID tripId,
            @RequestBody DeliveryTrips.PickupManifest manifest) {
        final long started =
                MethodTiming.start(
                        DeliveryTripController.class,
                        "confirmPickup(String,UUID,DeliveryTrips.PickupManifest)");
        try {
            var rider = devices.workspace(bearer);
            var stops =
                    trips.lockRiderPickup(
                            bearer, tripId, manifest == null ? null : manifest.code());
            for (var stop : stops) {
                workflow.transitionDeviceGroupedDispatch(stop.orderId(), rider.branchId(), tripId);
            }
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryTripController.class,
                    "confirmPickup(String,UUID,DeliveryTrips.PickupManifest)");
        }
    }

    /** Shows the assigned rider the expiring code to present to branch staff in person. */
    @PostMapping("/api/mobile/v1/rider/trips/{tripId}/pickup-code")
    public ResponseEntity<DeliveryTripPickupCodes.PickupCode> pickupCode(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @PathVariable UUID tripId) {
        final long started =
                MethodTiming.start(DeliveryTripController.class, "pickupCode(String,UUID)");
        try {
            if (!trips.available())
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.NOT_FOUND);
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(pickupCodes.issue(bearer, tripId));
        } finally {
            MethodTiming.finish(started, DeliveryTripController.class, "pickupCode(String,UUID)");
        }
    }

    /** Provides only the caller’s trip offers and active stop sequence. */
    @GetMapping("/api/mobile/v1/rider/trips")
    public ResponseEntity<RiderTrips> rider(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started = MethodTiming.start(DeliveryTripController.class, "rider(String)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(
                            new RiderTrips(
                                    trips.riderTrips(bearer),
                                    Instant.now().toEpochMilli(),
                                    trips.resolvedOfferNotificationIds(bearer)));
        } finally {
            MethodTiming.finish(started, DeliveryTripController.class, "rider(String)");
        }
    }

    /** Requests an eligible, short-lived offer for the online rider, never another rider. */
    @PostMapping("/api/mobile/v1/rider/trips/find-available")
    public ResponseEntity<Void> findAvailable(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started =
                MethodTiming.start(DeliveryTripController.class, "findAvailable(String)");
        try {
            if (!trips.findAvailableOffer(bearer))
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT,
                        "No eligible delivery offer right now. Try again shortly.");
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        } finally {
            MethodTiming.finish(started, DeliveryTripController.class, "findAvailable(String)");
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
            devices.location(
                    bearer,
                    location.latitude(),
                    location.longitude(),
                    location.sampledAtMillis(),
                    location.accuracy());
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(started, DeliveryTripController.class, "location(String,Location)");
        }
    }

    /** Customer-supplied delivery code, never included in rider trip data. */
    public record Handover(String code) {}

    /** Completes a single assigned stop. */
    @PostMapping("/api/mobile/v1/rider/trips/{tripId}/stops/{orderId}/complete")
    public ResponseEntity<Void> complete(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @PathVariable UUID tripId,
            @PathVariable long orderId,
            @RequestBody(required = false) Handover handover) {
        final long started =
                MethodTiming.start(
                        DeliveryTripController.class, "complete(String,UUID,long,Handover)");
        try {
            completion.complete(bearer, tripId, orderId, handover == null ? null : handover.code());
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(
                    started, DeliveryTripController.class, "complete(String,UUID,long,Handover)");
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

    /** Supervisor confirms actual handover and transfers undelivered packages. */
    @PostMapping("/api/admin/branches/{branchId}/delivery-dispatch/trips/{tripId}/rescue")
    public ResponseEntity<UUID> rescue(
            @PathVariable long branchId,
            @PathVariable UUID tripId,
            @RequestBody DeliveryTrips.Rescue request) {
        final long started =
                MethodTiming.start(
                        DeliveryTripController.class, "rescue(long,UUID,DeliveryTrips.Rescue)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(trips.rescue(branchId, tripId, request));
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryTripController.class,
                    "rescue(long,UUID,DeliveryTrips.Rescue)");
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
