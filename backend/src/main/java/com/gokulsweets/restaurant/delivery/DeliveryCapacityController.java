package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** HTTP endpoints for delivery capacity operations. */
@RestController
@RequiredArgsConstructor
public class DeliveryCapacityController {

    private final DeliveryCapacityService capacity;
    private final StaffAuthorizationService authorization;
    private final DeliveryOrderPreparationService preparation;

    @org.springframework.beans.factory.annotation.Autowired
    private RoadDeliveryRecommendation recommendation;

    /**
     * Handles {@code GET /api/admin/branches/{branchId}/delivery-zones/{zoneId}/windows} for
     * delivery capacity.
     *
     * @param branchId the branch id supplied to this method
     * @param zoneId the zone id supplied to this method
     * @return the {@code ResponseEntity<List<DeliveryCapacityService.Window>>} result
     */
    @GetMapping("/api/admin/branches/{branchId}/delivery-zones/{zoneId}/windows")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public ResponseEntity<List<DeliveryCapacityService.Window>> list(
            @PathVariable long branchId, @PathVariable long zoneId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryCapacityController.class, "list(long,long)");
        try {
            authorization.requireBranchAccess(branchId);
            if (!capacity.enabled()) return ResponseEntity.notFound().build();
            return ResponseEntity.ok(capacity.list(branchId, zoneId));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, DeliveryCapacityController.class, "list(long,long)");
        }
    }

    /**
     * Handles {@code PUT /api/admin/branches/{branchId}/delivery-zones/{zoneId}/windows} for
     * delivery capacity.
     *
     * @param branchId the branch id supplied to this method
     * @param zoneId the zone id supplied to this method
     * @param input the input supplied to this method
     * @return the {@code ResponseEntity<DeliveryCapacityService.Window>} result
     */
    @PutMapping("/api/admin/branches/{branchId}/delivery-zones/{zoneId}/windows")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public ResponseEntity<DeliveryCapacityService.Window> configure(
            @PathVariable long branchId,
            @PathVariable long zoneId,
            @Valid @RequestBody DeliveryCapacityService.WindowConfiguration input) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryCapacityController.class,
                        "configure(long,long,DeliveryCapacityService.WindowConfiguration)");
        try {
            authorization.requireBranchAccess(branchId);
            if (!capacity.enabled()) return ResponseEntity.notFound().build();
            return ResponseEntity.ok(capacity.configure(branchId, zoneId, input));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryCapacityController.class,
                    "configure(long,long,DeliveryCapacityService.WindowConfiguration)");
        }
    }

    private final java.util.concurrent.Semaphore quotePermits =
            new java.util.concurrent.Semaphore(4);

    /**
     * Handles {@code POST /api/storefront/delivery/quote} for delivery capacity.
     *
     * @param request the request supplied to this method
     * @param includePrice whether to include advisory checkout economics
     * @return the {@code ResponseEntity<DeliveryCapacityService.Quote>} result
     */
    @PostMapping("/api/storefront/delivery/quote")
    public ResponseEntity<DeliveryCapacityService.Quote> quote(
            @Valid @RequestBody DeliveryCapacityService.QuoteRequest request,
            @RequestParam(name = "includePrice", defaultValue = "false") boolean includePrice) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryCapacityController.class,
                        "quote(DeliveryCapacityService.QuoteRequest,boolean)");
        try {
            if (!capacity.enabled()) return ResponseEntity.notFound().build();
            if (!quotePermits.tryAcquire())
                return ResponseEntity.status(429).header("Retry-After", "3").build();
            try {
                var quote = capacity.quote(request);
                return ResponseEntity.ok(
                        includePrice ? preparation.withPriceEstimate(request, quote) : quote);
            } finally {
                quotePermits.release();
            }
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryCapacityController.class,
                    "quote(DeliveryCapacityService.QuoteRequest,boolean)");
        }
    }

    // Protect the public advisory endpoint from exhausting backend worker/DB capacity.
    private final java.util.concurrent.Semaphore menuPreviewPermits =
            new java.util.concurrent.Semaphore(2);

    // Two independent location checks can proceed without consuming menu-preview permits.
    private final java.util.concurrent.Semaphore locationCheckPermits =
            new java.util.concurrent.Semaphore(2);

    /** Checks a confirmed location before the customer browses or builds a cart. */
    @PostMapping("/api/storefront/delivery/location-check")
    public ResponseEntity<DeliveryCapacityService.LocationAvailability> locationCheck(
            @Valid @RequestBody DeliveryCapacityService.LocationRequest request) {
        long started =
                MethodTiming.start(
                        DeliveryCapacityController.class,
                        "locationCheck(DeliveryCapacityService.LocationRequest)");
        try {
            if (!capacity.enabled()) return ResponseEntity.notFound().build();
            if (!locationCheckPermits.tryAcquire())
                return ResponseEntity.status(429).header("Retry-After", "2").build();
            try {
                return ResponseEntity.ok(capacity.locationAvailability(request));
            } finally {
                locationCheckPermits.release();
            }
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryCapacityController.class,
                    "locationCheck(DeliveryCapacityService.LocationRequest)");
        }
    }

    /** Checks minimum portions without holding inventory or rider capacity. */
    @PostMapping("/api/storefront/delivery/menu-preview")
    public ResponseEntity<DeliveryCapacityService.MenuPreview> menuPreview(
            @Valid @RequestBody DeliveryCapacityService.QuoteRequest request,
            @org.springframework.web.bind.annotation.RequestParam(
                            name = "preferredArrival",
                            required = false)
                    @org.springframework.format.annotation.DateTimeFormat(
                            iso = org.springframework.format.annotation.DateTimeFormat.ISO.TIME)
                    java.time.LocalTime preferredArrival,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue = "false")
                    boolean progressive) {
        long started =
                MethodTiming.start(
                        DeliveryCapacityController.class,
                        "menuPreview(DeliveryCapacityService.QuoteRequest,java.time.LocalTime,boolean)");
        try {
            if (!capacity.enabled()) return ResponseEntity.notFound().build();
            if (!menuPreviewPermits.tryAcquire())
                return ResponseEntity.status(429).header("Retry-After", "5").build();
            try {
                return ResponseEntity.ok(
                        progressive
                                ? capacity.menuPreview(request, preferredArrival, true)
                                : capacity.menuPreview(request, preferredArrival));
            } finally {
                menuPreviewPermits.release();
            }
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryCapacityController.class,
                    "menuPreview(DeliveryCapacityService.QuoteRequest,java.time.LocalTime,boolean)");
        }
    }

    /** Finds a better eligible branch without reserving stock, capacity or payment. */
    @PostMapping("/api/storefront/delivery/alternatives")
    public ResponseEntity<RoadDeliveryRecommendation.Option> alternatives(
            @Valid @RequestBody DeliveryCapacityService.QuoteRequest request) {
        long started =
                MethodTiming.start(
                        DeliveryCapacityController.class,
                        "alternatives(DeliveryCapacityService.QuoteRequest)");
        try {
            return recommendation
                    .best(request)
                    .map(ResponseEntity::ok)
                    .orElseGet(() -> ResponseEntity.noContent().build());
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryCapacityController.class,
                    "alternatives(DeliveryCapacityService.QuoteRequest)");
        }
    }
}
