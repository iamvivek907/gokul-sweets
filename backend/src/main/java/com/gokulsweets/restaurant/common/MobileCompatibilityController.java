package com.gokulsweets.restaurant.common;

import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.security.StaffDeviceSessions;

import lombok.RequiredArgsConstructor;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** Advertises a backwards-compatible mobile contract without interrupting active work. */
@RestController
@RequiredArgsConstructor
public class MobileCompatibilityController {
    private final StaffDeviceSessions staffDeviceSessions;

    @Value("${gokul.mobile.recommended-build:3}")
    private int recommendedBuild;

    @Value("${gokul.rider-devices.enabled:false}")
    private boolean riderDevices;

    /** The currently supported API versions and the recommended app build. */
    public record Compatibility(
            int apiVersion,
            int recommendedBuild,
            boolean staffApprovedLogin,
            boolean riderApprovedLogin) {}

    /** Provides optional update guidance for existing clients. */
    @GetMapping("/api/mobile/v1/compatibility")
    public ResponseEntity<Compatibility> compatibility() {
        final long started =
                MethodTiming.start(MobileCompatibilityController.class, "compatibility()");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(
                            new Compatibility(
                                    1,
                                    recommendedBuild,
                                    staffDeviceSessions.available(),
                                    riderDevices));
        } finally {
            MethodTiming.finish(started, MobileCompatibilityController.class, "compatibility()");
        }
    }
}
