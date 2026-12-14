package com.gokulsweets.restaurant.staff.notification;

import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Native push registration scoped exclusively to the rider credential. */
@RestController
@RequestMapping("/api/mobile/v1/rider/push")
@RequiredArgsConstructor
public class RiderOfferPushController {
    private final RiderOfferPush push;

    /** Provider token registered by the authenticated native rider. */
    public record Registration(String platform, String token) {}

    /** Reports whether this phone can receive offers. */
    @GetMapping
    public ResponseEntity<RiderOfferPush.Health> health(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started = MethodTiming.start(RiderOfferPushController.class, "health(String)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(push.health(bearer));
        } finally {
            MethodTiming.finish(started, RiderOfferPushController.class, "health(String)");
        }
    }

    /** Registers a device token for the current rider only. */
    @PutMapping
    public ResponseEntity<Void> register(
            @RequestHeader(value = "Authorization", required = false) String bearer,
            @RequestBody Registration registration) {
        final long started =
                MethodTiming.start(RiderOfferPushController.class, "register(String,Registration)");
        try {
            push.register(bearer, registration.platform(), registration.token());
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(
                    started, RiderOfferPushController.class, "register(String,Registration)");
        }
    }

    /** Removes this phone's registration. */
    @DeleteMapping
    public ResponseEntity<Void> remove(
            @RequestHeader(value = "Authorization", required = false) String bearer) {
        final long started = MethodTiming.start(RiderOfferPushController.class, "remove(String)");
        try {
            push.remove(bearer);
            return ResponseEntity.noContent().build();
        } finally {
            MethodTiming.finish(started, RiderOfferPushController.class, "remove(String)");
        }
    }
}
