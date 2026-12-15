package com.gokulsweets.restaurant.staff.notification;

import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Manages the authenticated native staff device’s own notification registration. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/mobile/v1/staff/push")
public class NativeStaffPushController {
    private final NativeStaffPush push;

    /** Platform and native token returned by the operating system. */
    public record Registration(String platform, String token) {}

    /** Reports provider health without exposing device tokens. */
    @GetMapping
    public ResponseEntity<NativeStaffPush.Health> health(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started = MethodTiming.start(NativeStaffPushController.class, "health(String)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(push.health(bearer));
        } finally {
            MethodTiming.finish(started, NativeStaffPushController.class, "health(String)");
        }
    }

    /** Associates a native push token with a verified device. */
    @PutMapping
    public ResponseEntity<Void> register(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @RequestBody Registration registration) {
        final long started =
                MethodTiming.start(
                        NativeStaffPushController.class, "register(String,Registration)");
        try {
            push.register(bearer, registration.platform(), registration.token());
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(
                    started, NativeStaffPushController.class, "register(String,Registration)");
        }
    }

    /** Disables native push for the current device. */
    @DeleteMapping
    public ResponseEntity<Void> remove(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started = MethodTiming.start(NativeStaffPushController.class, "remove(String)");
        try {
            push.remove(bearer);
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(started, NativeStaffPushController.class, "remove(String)");
        }
    }

    /** Queues a test through the same delivery pipeline used for paid orders. */
    @PostMapping("/test")
    public ResponseEntity<Void> test(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started = MethodTiming.start(NativeStaffPushController.class, "test(String)");
        try {
            push.test(bearer);
            return ResponseEntity.accepted().build();
        } finally {
            MethodTiming.finish(started, NativeStaffPushController.class, "test(String)");
        }
    }
}
