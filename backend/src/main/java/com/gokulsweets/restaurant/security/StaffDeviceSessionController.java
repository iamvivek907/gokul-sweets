package com.gokulsweets.restaurant.security;

import com.gokulsweets.restaurant.observability.MethodTiming;

import jakarta.servlet.http.HttpServletRequest;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** Keeps native verification and renewal separate from credential issuance in the staff portal. */
@RestController
@RequiredArgsConstructor
public class StaffDeviceSessionController {

    private final StaffDeviceSessions sessions;

    /** Exchanges an approved username and device password without sending web cookies. */
    @PostMapping("/api/mobile/v1/staff/login")
    public ResponseEntity<ApprovedDeviceLogin.Session> login(
            @RequestBody ApprovedDeviceLogin input) {
        final long started =
                MethodTiming.start(
                        StaffDeviceSessionController.class, "login(ApprovedDeviceLogin)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(sessions.login(input));
        } finally {
            MethodTiming.finish(
                    started, StaffDeviceSessionController.class, "login(ApprovedDeviceLogin)");
        }
    }

    /** Returns the current account’s active devices in its selected authorized branch. */
    @GetMapping("/api/admin/auth/device-sessions")
    public ResponseEntity<List<StaffDeviceSessions.Device>> list(@RequestParam long branchId) {
        final long started = MethodTiming.start(StaffDeviceSessionController.class, "list(long)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(sessions.list(branchId));
        } finally {
            MethodTiming.finish(started, StaffDeviceSessionController.class, "list(long)");
        }
    }

    /**
     * Creates a device under the authenticated web account and selected branch.
     *
     * @param branchId authorized branch
     * @param request request carrying the verified staff cookie
     * @return one-time credential response
     */
    @PostMapping("/api/admin/auth/device-sessions")
    public ResponseEntity<StaffDeviceSessions.Issued> issue(
            @RequestParam long branchId, HttpServletRequest request) {
        final long started =
                MethodTiming.start(
                        StaffDeviceSessionController.class, "issue(long,HttpServletRequest)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(sessions.issue(branchId, StaffSessionService.cookie(request)));
        } finally {
            MethodTiming.finish(
                    started, StaffDeviceSessionController.class, "issue(long,HttpServletRequest)");
        }
    }

    /**
     * Revokes a selected device belonging to the current web account.
     *
     * @param id selected device
     * @return empty successful response
     */
    @DeleteMapping("/api/admin/auth/device-sessions/{id}")
    public ResponseEntity<Void> revoke(@PathVariable UUID id) {
        final long started = MethodTiming.start(StaffDeviceSessionController.class, "revoke(UUID)");
        try {
            sessions.revoke(id);
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(started, StaffDeviceSessionController.class, "revoke(UUID)");
        }
    }

    /**
     * Reads the native credential's narrow server-authorized scope.
     *
     * @param bearer native Authorization header
     * @return active device
     */
    @GetMapping("/api/mobile/v1/staff/session")
    public ResponseEntity<StaffDeviceSessions.Device> verify(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started =
                MethodTiming.start(StaffDeviceSessionController.class, "verify(String)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(sessions.verify(bearer));
        } finally {
            MethodTiming.finish(started, StaffDeviceSessionController.class, "verify(String)");
        }
    }

    /**
     * Renews an unexpired scoped native session.
     *
     * @param bearer native Authorization header
     * @return renewed lease and current scope
     */
    @PostMapping("/api/mobile/v1/staff/session/renew")
    public ResponseEntity<StaffDeviceSessions.Device> renew(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started =
                MethodTiming.start(StaffDeviceSessionController.class, "renew(String)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(sessions.renew(bearer));
        } finally {
            MethodTiming.finish(started, StaffDeviceSessionController.class, "renew(String)");
        }
    }

    /**
     * Signs out only the native device identified by the credential.
     *
     * @param bearer native Authorization header
     * @return empty successful response
     */
    @DeleteMapping("/api/mobile/v1/staff/session")
    public ResponseEntity<Void> signOut(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started =
                MethodTiming.start(StaffDeviceSessionController.class, "signOut(String)");
        try {
            sessions.signOut(bearer);
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(started, StaffDeviceSessionController.class, "signOut(String)");
        }
    }

    /** Lists authorized branch devices for managers. */
    @GetMapping("/api/admin/branches/{branchId}/staff-devices")
    public ResponseEntity<List<StaffDeviceSessions.Device>> managed(@PathVariable long branchId) {
        final long started =
                MethodTiming.start(StaffDeviceSessionController.class, "managed(long)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(sessions.managedList(branchId));
        } finally {
            MethodTiming.finish(started, StaffDeviceSessionController.class, "managed(long)");
        }
    }

    /** Revokes a branch device on behalf of the manager. */
    @DeleteMapping("/api/admin/branches/{branchId}/staff-devices/{id}")
    public ResponseEntity<Void> managedRevoke(@PathVariable long branchId, @PathVariable UUID id) {
        final long started =
                MethodTiming.start(StaffDeviceSessionController.class, "managedRevoke(long,UUID)");
        try {
            sessions.managedRevoke(branchId, id);
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(
                    started, StaffDeviceSessionController.class, "managedRevoke(long,UUID)");
        }
    }
}
