package com.gokulsweets.restaurant.order.controller;

import com.gokulsweets.restaurant.customer.identity.TrustedCheckoutIdentity;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.service.PickupCheckoutRecovery;

import jakarta.servlet.http.HttpServletRequest;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

/** Reconciles an opaque orphaned pickup attempt without returning customer details. */
@RestController
@RequiredArgsConstructor
public class PickupCheckoutRecoveryController {
    private final PickupCheckoutRecovery recovery;
    private final TrustedCheckoutIdentity identity;

    /**
     * Returns only an owned order reference or confirmation that the missing attempt is retired.
     */
    @PostMapping("/api/orders/checkout-recovery")
    public ResponseEntity<PickupCheckoutRecovery.Result> recover(
            @RequestHeader("Idempotency-Key") UUID key, HttpServletRequest request) {
        final long started =
                MethodTiming.start(
                        PickupCheckoutRecoveryController.class, "recover(UUID,HttpServletRequest)");
        try {
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(recovery.recover(key, identity.token(request)));
        } finally {
            MethodTiming.finish(
                    started,
                    PickupCheckoutRecoveryController.class,
                    "recover(UUID,HttpServletRequest)");
        }
    }
}
