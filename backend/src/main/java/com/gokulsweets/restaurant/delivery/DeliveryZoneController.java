package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** HTTP endpoints for delivery zone operations. */
@RestController
@RequiredArgsConstructor
@Validated
public class DeliveryZoneController {

    private final DeliveryZoneService service;
    private final StaffAuthorizationService authorization;

    /**
     * Handles {@code GET /api/admin/branches/{branchId}/delivery-zones} for delivery zone.
     *
     * <p>Delegates to {@code service.enabled(...)}, {@code service.list(...)}.
     *
     * @param branchId the branch id supplied to this method
     * @return the {@code ResponseEntity<List<DeliveryZoneService.Zone>>} result
     */
    @GetMapping("/api/admin/branches/{branchId}/delivery-zones")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public ResponseEntity<List<DeliveryZoneService.Zone>> list(@PathVariable long branchId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryZoneController.class, "list(long)");
        try {
            authorization.requireBranchAccess(branchId);
            if (!service.enabled()) return ResponseEntity.notFound().build();
            return ResponseEntity.ok(service.list(branchId));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, DeliveryZoneController.class, "list(long)");
        }
    }

    /**
     * Handles {@code PUT /api/admin/branches/{branchId}/delivery-zones} for delivery zone.
     *
     * <p>Delegates to {@code service.enabled(...)}, {@code service.configure(...)}.
     *
     * @param branchId the branch id supplied to this method
     * @param request the request supplied to this method
     * @return the {@code ResponseEntity<DeliveryZoneService.Zone>} result
     */
    @PutMapping("/api/admin/branches/{branchId}/delivery-zones")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public ResponseEntity<DeliveryZoneService.Zone> configure(
            @PathVariable long branchId,
            @Valid @RequestBody DeliveryZoneService.Configuration request) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryZoneController.class,
                        "configure(long,DeliveryZoneService.Configuration)");
        try {
            authorization.requireBranchAccess(branchId);
            if (!service.enabled()) return ResponseEntity.notFound().build();
            return ResponseEntity.ok(service.configure(branchId, request));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryZoneController.class,
                    "configure(long,DeliveryZoneService.Configuration)");
        }
    }

    /** Creates a fresh zone rather than reviving historical schedules. */
    @PostMapping("/api/admin/branches/{branchId}/delivery-zones")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public ResponseEntity<DeliveryZoneService.Zone> create(
            @PathVariable long branchId,
            @Valid @RequestBody DeliveryZoneService.Configuration request) {
        long started =
                MethodTiming.start(
                        DeliveryZoneController.class,
                        "create(long,DeliveryZoneService.Configuration)");
        try {
            authorization.requireBranchAccess(branchId);
            if (!service.enabled()) return ResponseEntity.notFound().build();
            return ResponseEntity.ok(service.create(branchId, request));
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryZoneController.class,
                    "create(long,DeliveryZoneService.Configuration)");
        }
    }

    /** Updates the selected identity, never a newly created replacement. */
    @PutMapping("/api/admin/branches/{branchId}/delivery-zones/{zoneId}")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public ResponseEntity<DeliveryZoneService.Zone> edit(
            @PathVariable long branchId,
            @PathVariable long zoneId,
            @Valid @RequestBody DeliveryZoneService.Configuration request) {
        long started =
                MethodTiming.start(
                        DeliveryZoneController.class,
                        "edit(long,long,DeliveryZoneService.Configuration)");
        try {
            authorization.requireBranchAccess(branchId);
            if (!service.enabled()) return ResponseEntity.notFound().build();
            return ResponseEntity.ok(service.edit(branchId, zoneId, request));
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryZoneController.class,
                    "edit(long,long,DeliveryZoneService.Configuration)");
        }
    }

    /** Removes a zone from setup while preserving orders and reservation history. */
    @DeleteMapping("/api/admin/branches/{branchId}/delivery-zones/{zoneId}")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public ResponseEntity<Void> archive(
            @PathVariable long branchId,
            @PathVariable long zoneId,
            @RequestParam(required = false) Long expectedRevision) {
        long started = MethodTiming.start(DeliveryZoneController.class, "archive(long,long,Long)");
        try {
            authorization.requireBranchAccess(branchId);
            if (!service.enabled()) return ResponseEntity.notFound().build();
            service.archive(branchId, zoneId, expectedRevision);
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(started, DeliveryZoneController.class, "archive(long,long,Long)");
        }
    }

    /** Lists only the product names and IDs that can be selected for this branch's zones. */
    @GetMapping("/api/admin/branches/{branchId}/delivery-zones/products")
    @PreAuthorize("hasAuthority('BRANCH_MANAGE')")
    public ResponseEntity<List<DeliveryZoneService.EligibleProduct>> products(
            @PathVariable long branchId) {
        final long started = MethodTiming.start(DeliveryZoneController.class, "products(long)");
        try {
            authorization.requireBranchAccess(branchId);
            if (!service.enabled()) return ResponseEntity.notFound().build();
            return ResponseEntity.ok(service.eligibleProducts(branchId));
        } finally {
            MethodTiming.finish(started, DeliveryZoneController.class, "products(long)");
        }
    }

    /**
     * Handles {@code GET /api/storefront/delivery/coverage} for delivery zone.
     *
     * <p>Delegates to {@code service.enabled(...)}, {@code service.coverage(...)}.
     *
     * @param locality the locality supplied to this method
     * @param postalCode the postal code supplied to this method
     * @return the {@code ResponseEntity<DeliveryZoneService.Coverage>} result
     */
    @GetMapping("/api/storefront/delivery/coverage")
    public ResponseEntity<DeliveryZoneService.Coverage> coverage(
            @RequestParam @NotBlank @Size(min = 2, max = 120) String locality,
            @RequestParam @NotBlank @Pattern(regexp = "[0-9]{6}") String postalCode) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryZoneController.class, "coverage(String,String)");
        try {
            if (!service.enabled()) return ResponseEntity.notFound().build();
            return ResponseEntity.ok(service.coverage(locality, postalCode));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryZoneController.class,
                    "coverage(String,String)");
        }
    }
}
