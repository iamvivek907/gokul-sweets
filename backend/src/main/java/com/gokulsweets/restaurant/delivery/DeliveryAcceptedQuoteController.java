package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.customer.identity.TrustedCheckoutIdentity;
import com.gokulsweets.restaurant.customer.identity.VerifiedOrderOwnership;
import com.gokulsweets.restaurant.observability.MethodTiming;

import jakarta.servlet.http.HttpServletRequest;

import lombok.RequiredArgsConstructor;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Customer price preview. It does not create an order or reserve a rider or stock. */
@RestController
@RequiredArgsConstructor
public class DeliveryAcceptedQuoteController {

    private final EnhancementProperties flags;

    private final DeliveryAcceptedQuoteService quotes;
    private final VerifiedOrderOwnership ownership;
    private final TrustedCheckoutIdentity identity;

    /**
     * Handles {@code POST /api/storefront/delivery/accepted-quote} for delivery accepted quote.
     *
     * @param request the request supplied to this method
     * @param servletRequest authenticated checkout context
     * @return the {@code ResponseEntity<DeliveryAcceptedQuoteService.Quote>} result
     */
    @PostMapping("/api/storefront/delivery/accepted-quote")
    public ResponseEntity<DeliveryAcceptedQuoteService.Quote> preview(
            @RequestBody DeliveryOrderCreationService.CreateRequest request,
            HttpServletRequest servletRequest) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryAcceptedQuoteController.class,
                        "preview(DeliveryOrderCreationService.CreateRequest,HttpServletRequest)");
        try {
            if (!flags.isDeliveryAcceptedQuote()
                    || !flags.isDeliveryAddressBoundaries()
                    || !flags.isDeliveryRiderHolds()) return ResponseEntity.notFound().build();
            if (flags.deliveryCheckoutReady() && request != null) {
                boolean verified =
                        ownership.requireDeliveryCheckoutIdentity(
                                request.customerPhone(), identity.token(servletRequest));
                return ResponseEntity.ok()
                        .cacheControl(CacheControl.noStore())
                        .body(quotes.preview(request, verified));
            }
            return ResponseEntity.ok()
                    .cacheControl(CacheControl.noStore())
                    .body(quotes.preview(request));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryAcceptedQuoteController.class,
                    "preview(DeliveryOrderCreationService.CreateRequest,HttpServletRequest)");
        }
    }
}
