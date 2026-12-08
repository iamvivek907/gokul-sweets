package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.customer.identity.TrustedCheckoutIdentity;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.service.CheckoutReservationExpiryProcessor;

import jakarta.servlet.http.HttpServletRequest;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** Accepts a recently signed delivery price and creates a pending payment order atomically. */
@RestController
@RequiredArgsConstructor
public class DeliveryOrderController {

    private final EnhancementProperties flags;

    private final DeliveryOrderCreationService orders;

    private final TrustedCheckoutIdentity identity;

    private final CheckoutReservationExpiryProcessor expiry;

    /**
     * Order-scoped release proof kept by the checkout attempt.
     *
     * @param reservationReleaseKey one-time random checkout key
     */
    public record AbandonRequest(UUID reservationReleaseKey) {}

    /**
     * Releases a matching, unpaid delivery reservation without requiring a live customer session.
     * All valid request shapes receive the same status regardless of reservation state.
     *
     * @param orderNumber order reference from the checkout response
     * @param request release proof for this order
     * @return an empty, non-cacheable response
     */
    @PostMapping("/api/storefront/delivery/orders/{orderNumber}/abandon")
    public ResponseEntity<Void> abandon(
            @PathVariable String orderNumber, @RequestBody AbandonRequest request) {
        final long started =
                MethodTiming.start(DeliveryOrderController.class, "abandon(String,AbandonRequest)");
        try {
            expiry.abandonDeliveryReservation(orderNumber, request.reservationReleaseKey());
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        } finally {
            MethodTiming.finish(
                    started, DeliveryOrderController.class, "abandon(String,AbandonRequest)");
        }
    }

    /**
     * Looks up an earlier checkout without creating a second reservation.
     *
     * @param attemptKey original checkout idempotency key
     * @param request checkout-scoped reservation proof
     * @param servletRequest the current customer identity context
     * @return current reservation or an empty response when it has not been found
     */
    @PostMapping("/api/storefront/delivery/orders/recover")
    public ResponseEntity<DeliveryOrderCreationService.Created> recover(
            @RequestHeader("Idempotency-Key") UUID attemptKey,
            @RequestBody AbandonRequest request,
            HttpServletRequest servletRequest) {
        final long started =
                MethodTiming.start(
                        DeliveryOrderController.class,
                        "recover(UUID,AbandonRequest,HttpServletRequest)");
        try {
            var order =
                    orders.recover(
                            attemptKey,
                            request.reservationReleaseKey(),
                            identity.token(servletRequest));
            return order.map(
                            found ->
                                    ResponseEntity.ok()
                                            .cacheControl(CacheControl.noStore())
                                            .body(found))
                    .orElseGet(
                            () ->
                                    ResponseEntity.noContent()
                                            .cacheControl(CacheControl.noStore())
                                            .build());
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryOrderController.class,
                    "recover(UUID,AbandonRequest,HttpServletRequest)");
        }
    }

    /**
     * Proof used to retire a delivery price that may still be creating an order.
     *
     * @param reservationReleaseKey release key issued with the original quote
     * @param attemptProof signed proof for both checkout keys
     */
    public record RetireRequest(UUID reservationReleaseKey, String attemptProof) {}

    /**
     * Closes a matching unpaid delivery attempt before the browser can replace it.
     *
     * @param attemptKey original checkout idempotency key
     * @param request proof for the original checkout
     * @param servletRequest current checkout identity context
     * @return an empty response once the prior attempt is closed
     */
    @PostMapping("/api/storefront/delivery/orders/retire")
    public ResponseEntity<Void> retire(
            @RequestHeader("Idempotency-Key") UUID attemptKey,
            @RequestBody RetireRequest request,
            HttpServletRequest servletRequest) {
        final long started =
                MethodTiming.start(
                        DeliveryOrderController.class,
                        "retire(UUID,RetireRequest,HttpServletRequest)");
        try {
            orders.retire(
                    attemptKey,
                    request.reservationReleaseKey(),
                    request.attemptProof(),
                    identity.token(servletRequest));
            return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryOrderController.class,
                    "retire(UUID,RetireRequest,HttpServletRequest)");
        }
    }

    /**
     * Handles {@code POST /api/storefront/delivery/orders} for delivery order.
     *
     * @param idempotencyKey the idempotency key supplied to this method
     * @param request the request supplied to this method
     * @param servletRequest the servlet request supplied to this method
     * @return the {@code ResponseEntity<DeliveryOrderCreationService.Created>} result
     */
    @PostMapping("/api/storefront/delivery/orders")
    public ResponseEntity<DeliveryOrderCreationService.Created> create(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody DeliveryOrderCreationService.CreateRequest request,
            HttpServletRequest servletRequest) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryOrderController.class,
                        "create(String,DeliveryOrderCreationService.CreateRequest,HttpServletRequest)");
        try {
            if (!flags.deliveryCheckoutReady()) return ResponseEntity.notFound().build();
            return ResponseEntity.status(HttpStatus.CREATED)
                    .cacheControl(CacheControl.noStore())
                    .body(orders.create(request, idempotencyKey, identity.token(servletRequest)));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryOrderController.class,
                    "create(String,DeliveryOrderCreationService.CreateRequest,HttpServletRequest)");
        }
    }
}
