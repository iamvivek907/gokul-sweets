package com.gokulsweets.restaurant.security;

import com.gokulsweets.restaurant.customer.identity.IdentityClientConnection;
import com.gokulsweets.restaurant.observability.MethodTiming;

import jakarta.servlet.http.HttpServletRequest;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

/** Isolated native OTP routes and owner-controlled phone registration. */
@RestController
@RequiredArgsConstructor
public class WorkforcePhoneOtpController {
    private final WorkforcePhoneOtp otp;
    private final IdentityClientConnection connections;
    private final java.util.concurrent.Semaphore verifySlots =
            new java.util.concurrent.Semaphore(16);
    // Two provider calls have five-second timeouts each; failures use one public deadline.
    private static final long FAILURE_NANOS = java.time.Duration.ofSeconds(11).toNanos();

    /** Phone supplied only to request an SMS; provider verifies the identity. */
    public record Start(String phone) {}

    /** One short-lived challenge and the user's numeric OTP. */
    public record Verify(UUID challenge, String otp) {}

    /** Empty phone removes the registration and revokes its credentials. */
    public record Register(String phone, Long expectedRevision) {}

    /** Sends a bounded SMS challenge for a registered role. */
    @PostMapping("/api/mobile/v1/{role:staff|rider}/otp/start")
    public ResponseEntity<WorkforcePhoneOtp.Challenge> start(
            @PathVariable String role, @RequestBody Start input, HttpServletRequest request) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtpController.class,
                        "start(String,Start,HttpServletRequest)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(otp.start(role, input.phone(), secureSource(request)));
        } finally {
            MethodTiming.finish(
                    started,
                    WorkforcePhoneOtpController.class,
                    "start(String,Start,HttpServletRequest)");
        }
    }

    /** Issues a scoped native session after successful provider verification. */
    @PostMapping("/api/mobile/v1/{role:staff|rider}/otp/verify")
    public ResponseEntity<ApprovedDeviceLogin.Session> verify(
            @PathVariable String role, @RequestBody Verify input, HttpServletRequest request) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtpController.class,
                        "verify(String,Verify,HttpServletRequest)");
        try {
            String source = secureSource(request);
            otp.limitVerification(role, source);
            if (!verifySlots.tryAcquire())
                throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
            long deadline = System.nanoTime() + FAILURE_NANOS;
            try {
                return ResponseEntity.ok()
                        .cacheControl(CacheControl.noStore())
                        .body(otp.verify(role, input.challenge(), input.otp()));
            } catch (ResponseStatusException failure) {
                if (failure.getStatusCode() != HttpStatus.UNAUTHORIZED) throw failure;
                while (!Thread.currentThread().isInterrupted() && System.nanoTime() < deadline) {
                    java.util.concurrent.locks.LockSupport.parkNanos(deadline - System.nanoTime());
                }
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            } finally {
                verifySlots.release();
            }
        } finally {
            MethodTiming.finish(
                    started,
                    WorkforcePhoneOtpController.class,
                    "verify(String,Verify,HttpServletRequest)");
        }
    }

    /** Requires TLS and uses only server-observed or explicitly trusted forwarding information. */
    private String secureSource(HttpServletRequest request) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtpController.class, "secureSource(HttpServletRequest)");
        try {
            try {
                var connection = connections.resolve(request);
                if (!connection.secure()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
                return connection.sourceAddress();
            } catch (IllegalStateException invalid) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            }
        } finally {
            MethodTiming.finish(
                    started, WorkforcePhoneOtpController.class, "secureSource(HttpServletRequest)");
        }
    }

    /** Returns the owner-managed login phone for this account and branch. */
    @GetMapping("/api/admin/branches/{branch}/workforce-otp/{role:staff|rider}/{account}")
    public ResponseEntity<WorkforcePhoneOtp.Registration> registration(
            @PathVariable long branch, @PathVariable String role, @PathVariable long account) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtpController.class, "registration(long,String,long)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(otp.registration(role, branch, account));
        } finally {
            MethodTiming.finish(
                    started, WorkforcePhoneOtpController.class, "registration(long,String,long)");
        }
    }

    /** Registers or removes a number with explicit owner authorization. */
    @PutMapping("/api/admin/branches/{branch}/workforce-otp/{role:staff|rider}/{account}")
    public ResponseEntity<WorkforcePhoneOtp.Registration> register(
            @PathVariable long branch,
            @PathVariable String role,
            @PathVariable long account,
            @RequestBody Register input) {
        final long started =
                MethodTiming.start(
                        WorkforcePhoneOtpController.class, "register(long,String,long,Register)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(
                            otp.register(
                                    role,
                                    branch,
                                    account,
                                    input.phone(),
                                    input.expectedRevision()));
        } finally {
            MethodTiming.finish(
                    started,
                    WorkforcePhoneOtpController.class,
                    "register(long,String,long,Register)");
        }
    }
}
