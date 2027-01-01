package com.gokulsweets.restaurant.security;

import com.gokulsweets.restaurant.observability.MethodTiming;

import jakarta.servlet.http.HttpServletRequest;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/** Isolated native OTP routes and owner-controlled phone registration. */
@RestController
@RequiredArgsConstructor
public class WorkforcePhoneOtpController {
    private final WorkforcePhoneOtp otp;

    /** Phone supplied only to request an SMS; provider verifies the identity. */
    public record Start(String phone) {}

    /** One short-lived challenge and the user's numeric OTP. */
    public record Verify(UUID challenge, String otp) {}

    /** Empty phone removes the registration and revokes its credentials. */
    public record Register(String phone) {}

    /** Sends a bounded SMS challenge for a registered role. */
    @PostMapping("/api/mobile/v1/{role:staff|rider}/otp/start")
    public ResponseEntity<WorkforcePhoneOtp.Challenge> start(
            @PathVariable String role, @RequestBody Start input, HttpServletRequest request) {
        final long started = MethodTiming.start(WorkforcePhoneOtpController.class, "start(String,Start,HttpServletRequest)");
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(otp.start(role, input.phone(), request.getRemoteAddr()));
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtpController.class, "start(String,Start,HttpServletRequest)");
        }
    }

    /** Issues a scoped native session after successful provider verification. */
    @PostMapping("/api/mobile/v1/{role:staff|rider}/otp/verify")
    public ResponseEntity<ApprovedDeviceLogin.Session> verify(
            @PathVariable String role, @RequestBody Verify input) {
        final long started = MethodTiming.start(WorkforcePhoneOtpController.class, "verify(String,Verify)");
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(otp.verify(role, input.challenge(), input.otp()));
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtpController.class, "verify(String,Verify)");
        }
    }

    /** Returns the owner-managed login phone for this account and branch. */
    @GetMapping("/api/admin/branches/{branch}/workforce-otp/{role:staff|rider}/{account}")
    public ResponseEntity<WorkforcePhoneOtp.Registration> registration(
            @PathVariable long branch, @PathVariable String role, @PathVariable long account) {
        final long started = MethodTiming.start(WorkforcePhoneOtpController.class, "registration(long,String,long)");
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(otp.registration(role, branch, account));
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtpController.class, "registration(long,String,long)");
        }
    }

    /** Registers or removes a number with explicit owner authorization. */
    @PutMapping("/api/admin/branches/{branch}/workforce-otp/{role:staff|rider}/{account}")
    public ResponseEntity<WorkforcePhoneOtp.Registration> register(
            @PathVariable long branch, @PathVariable String role, @PathVariable long account,
            @RequestBody Register input) {
        final long started = MethodTiming.start(WorkforcePhoneOtpController.class, "register(long,String,long,Register)");
        try {
            return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                    .body(otp.register(role, branch, account, input.phone()));
        } finally {
            MethodTiming.finish(started, WorkforcePhoneOtpController.class, "register(long,String,long,Register)");
        }
    }
}
