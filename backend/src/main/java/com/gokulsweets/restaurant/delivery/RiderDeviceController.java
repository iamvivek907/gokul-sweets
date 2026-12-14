package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Separates rider bearer endpoints from branch-supervisor session endpoints. */
@RestController
@RequiredArgsConstructor
public class RiderDeviceController {
    private final RiderDevices riders;

    /** Rider-selected shift command. */
    public record Shift(String state) {}

    /** Reads the current approved rider workspace. */
    @GetMapping("/api/mobile/v1/rider/workspace")
    public ResponseEntity<RiderDevices.Workspace> workspace(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started = MethodTiming.start(RiderDeviceController.class, "workspace(String)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(riders.workspace(bearer));
        } finally {
            MethodTiming.finish(started, RiderDeviceController.class, "workspace(String)");
        }
    }

    /** Sets the current rider’s shift or renews presence. */
    @PostMapping("/api/mobile/v1/rider/shift")
    public ResponseEntity<Void> shift(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @RequestBody Shift command) {
        final long started = MethodTiming.start(RiderDeviceController.class, "shift(String,Shift)");
        try {
            riders.shift(bearer, command.state());
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        } finally {
            MethodTiming.finish(started, RiderDeviceController.class, "shift(String,Shift)");
        }
    }

    /** Reads device and shift status for branch dispatch. */
    @GetMapping("/api/admin/branches/{branchId}/delivery-dispatch/rider-devices")
    public ResponseEntity<List<RiderDevices.Roster>> roster(@PathVariable long branchId) {
        final long started = MethodTiming.start(RiderDeviceController.class, "roster(long)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(riders.roster(branchId));
        } finally {
            MethodTiming.finish(started, RiderDeviceController.class, "roster(long)");
        }
    }

    /** Issues an approved device credential for a selected roster member. */
    @PostMapping("/api/admin/branches/{branchId}/delivery-dispatch/rider-devices/{riderId}")
    public ResponseEntity<RiderDevices.Enrollment> issue(
            @PathVariable long branchId, @PathVariable long riderId) {
        final long started = MethodTiming.start(RiderDeviceController.class, "issue(long,long)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(riders.enroll(branchId, riderId));
        } finally {
            MethodTiming.finish(started, RiderDeviceController.class, "issue(long,long)");
        }
    }

    /** Revokes a rider credential and optionally suspends the rider account. */
    @DeleteMapping("/api/admin/branches/{branchId}/delivery-dispatch/rider-devices/{riderId}")
    public ResponseEntity<Void> revoke(
            @PathVariable long branchId,
            @PathVariable long riderId,
            @RequestParam(defaultValue = "false") boolean suspend) {
        final long started =
                MethodTiming.start(RiderDeviceController.class, "revoke(long,long,boolean)");
        try {
            riders.revoke(branchId, riderId, suspend);
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        } finally {
            MethodTiming.finish(started, RiderDeviceController.class, "revoke(long,long,boolean)");
        }
    }

    /** Signs out the current phone by revoking its bearer. */
    @DeleteMapping("/api/mobile/v1/rider/session")
    public ResponseEntity<Void> signOut(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started = MethodTiming.start(RiderDeviceController.class, "signOut(String)");
        try {
            riders.signOut(bearer);
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(started, RiderDeviceController.class, "signOut(String)");
        }
    }

    /** Restores a suspended rider to the roster without restoring the old credential. */
    @PostMapping(
            "/api/admin/branches/{branchId}/delivery-dispatch/rider-devices/{riderId}/reactivate")
    public ResponseEntity<Void> reactivate(
            @PathVariable long branchId, @PathVariable long riderId) {
        final long started =
                MethodTiming.start(RiderDeviceController.class, "reactivate(long,long)");
        try {
            riders.reactivate(branchId, riderId);
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(started, RiderDeviceController.class, "reactivate(long,long)");
        }
    }
}
