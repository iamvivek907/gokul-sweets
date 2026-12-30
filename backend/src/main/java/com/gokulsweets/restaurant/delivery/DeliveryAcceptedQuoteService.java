package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.delivery.topology.ZoneLookupService;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.service.model.OrderCalculationResult;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** Signed delivery price shared by gated storefront preview and order creation. */
@Service
public class DeliveryAcceptedQuoteService {

    private final EnhancementProperties flags;

    private final DeliveryOrderPreparationService preparation;

    private final Clock clock;

    @Value("${checkout.quote-signing-key:}")
    private String signingKey;

    /**
     * Creates a delivery accepted quote service instance.
     *
     * @param flags the flags
     * @param preparation the preparation
     * @param inventoryClock the inventory clock
     */
    public DeliveryAcceptedQuoteService(
            EnhancementProperties flags,
            DeliveryOrderPreparationService preparation,
            Clock inventoryClock) {
        this.flags = flags;
        this.preparation = preparation;
        this.clock = inventoryClock;
    }

    /**
     * Immutable line data contract.
     *
     * @param productId the stable product identifier
     * @param subtotal the line amount before food tax
     * @param productName the product name
     * @param unitPrice the unit price
     * @param taxRate the tax rate
     * @param taxAmount the tax amount
     * @param totalAmount the total amount
     */
    public record Line(
            Long productId,
            String subtotal,
            String productName,
            String unitPrice,
            String taxRate,
            String taxAmount,
            String totalAmount) {}

    /** Server-issued keys and proof scoped to one delivery attempt and its price deadline. */
    public record Attempt(UUID idempotencyKey, UUID releaseKey, String proof) {}

    /**
     * Immutable quote data contract.
     *
     * @param windowId the window id
     * @param serviceDate the service date
     * @param startsAt the starts at
     * @param endsAt the ends at
     * @param items the items
     * @param subtotal the subtotal
     * @param taxAmount the tax amount
     * @param priorityCharge the priority charge
     * @param deliveryFee the delivery fee
     * @param totalAmount the total amount
     * @param currency the currency
     * @param expiresAt the expires at
     * @param token the token
     * @param paymentFee the payment fee
     * @param paymentFeeTax the payment fee tax
     * @param paymentFeeRate the payment fee rate
     * @param attempt server-issued reservation keys for this price
     */
    public record Quote(
            long windowId,
            String serviceDate,
            String startsAt,
            String endsAt,
            List<Line> items,
            String subtotal,
            String taxAmount,
            String priorityCharge,
            String deliveryFee,
            String totalAmount,
            String currency,
            String expiresAt,
            String token,
            String paymentFee,
            String paymentFeeTax,
            String paymentFeeRate,
            Attempt attempt,
            String earliestArrivalAt) {

        /**
         * Creates a quote instance.
         *
         * @param windowId the window id
         * @param serviceDate the service date
         * @param startsAt the starts at
         * @param endsAt the ends at
         * @param items the items
         * @param subtotal the subtotal
         * @param taxAmount the tax amount
         * @param priorityCharge the priority charge
         * @param deliveryFee the delivery fee
         * @param totalAmount the total amount
         * @param currency the currency
         * @param expiresAt the expires at
         * @param token the token
         */
        public Quote(
                long windowId,
                String serviceDate,
                String startsAt,
                String endsAt,
                List<Line> items,
                String subtotal,
                String taxAmount,
                String priorityCharge,
                String deliveryFee,
                String totalAmount,
                String currency,
                String expiresAt,
                String token) {
            this(
                    windowId,
                    serviceDate,
                    startsAt,
                    endsAt,
                    items,
                    subtotal,
                    taxAmount,
                    priorityCharge,
                    deliveryFee,
                    totalAmount,
                    currency,
                    expiresAt,
                    token,
                    "0.00",
                    "0.00",
                    "0.00",
                    null,
                    null);
        }
    }

    /**
     * Previews delivery accepted quote data and returns the {@code Quote} result.
     *
     * <p>Delegates to {@code DeliveryOrderCreationService.validate(...)}.
     *
     * @param request the request supplied to this method
     * @return the {@code Quote} result
     */
    @Transactional(readOnly = true)
    public Quote preview(DeliveryOrderCreationService.CreateRequest request) {
        final long started =
                MethodTiming.start(
                        DeliveryAcceptedQuoteService.class,
                        "preview(DeliveryOrderCreationService.CreateRequest)");
        try {
            return preview(request, false);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryAcceptedQuoteService.class,
                    "preview(DeliveryOrderCreationService.CreateRequest)");
        }
    }

    /** Bind the reviewed checkout to its verified or guest identity mode. */
    @Transactional(readOnly = true)
    public Quote preview(DeliveryOrderCreationService.CreateRequest request, boolean verified) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryAcceptedQuoteService.class,
                        "preview(DeliveryOrderCreationService.CreateRequest,boolean)");
        try {
            requireEnabled();
            DeliveryOrderCreationService.validate(request);
            var prepared = preparation.prepare(request.quote(), request.windowId());
            var window = prepared.window();
            long expiry =
                    Math.min(
                            Instant.now(clock).plusSeconds(300).getEpochSecond(),
                            DeliveryCapacityService.latestPaymentAt(window, prepared.road())
                                    .atZone(clock.getZone())
                                    .toEpochSecond());
            // The provider needs time to open and complete hosted payment before the
            // rider's latest payable time. Use the same cutoff as the capacity quote.
            if (prepared.paymentInitiationDeadline() != null)
                expiry =
                        Math.min(
                                expiry,
                                prepared.paymentInitiationDeadline()
                                        .atZone(clock.getZone())
                                        .toEpochSecond());
            if (expiry <= Instant.now(clock).getEpochSecond())
                throw new IllegalStateException("Delivery estimate expired. Check delivery again.");
            String token =
                    expiry
                            + "."
                            + sign(
                                    expiry
                                            + ":"
                                            + (verified ? "verified:" : "guest:")
                                            + payload(
                                                    request,
                                                    prepared.price(),
                                                    prepared.economics(),
                                                    window,
                                                    prepared.road()));
            var price = prepared.price();
            return new Quote(
                    window.id(),
                    window.serviceDate().toString(),
                    window.startsAt().toString(),
                    window.endsAt().toString(),
                    price.items().stream()
                            .map(
                                    item ->
                                            new Line(
                                                    item.product().getId(),
                                                    item.lineTotal()
                                                            .subtract(item.taxAmount())
                                                            .toPlainString(),
                                                    item.product().getName(),
                                                    item.unitPrice().toPlainString(),
                                                    item.taxRate().toPlainString(),
                                                    item.taxAmount().toPlainString(),
                                                    item.lineTotal().toPlainString()))
                            .toList(),
                    price.subtotal().toPlainString(),
                    price.taxAmount().toPlainString(),
                    price.priorityCharge().toPlainString(),
                    prepared.economics().fee().toPlainString(),
                    price.totalAmount().add(prepared.economics().fee()).toPlainString(),
                    "INR",
                    Instant.ofEpochSecond(expiry).toString(),
                    token,
                    price.paymentFee().toPlainString(),
                    price.paymentFeeTax().toPlainString(),
                    price.paymentFeeRate().toPlainString(),
                    issueAttempt(expiry),
                    window.earliestArrivalAt() == null
                            ? null
                            : window.earliestArrivalAt().toString());
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryAcceptedQuoteService.class,
                    "preview(DeliveryOrderCreationService.CreateRequest,boolean)");
        }
    }

    /** Verifies baseline quotes issued before road coverage was enabled for a branch. */
    public void accept(
            DeliveryOrderCreationService.CreateRequest request,
            OrderCalculationResult price,
            DeliveryEconomicsService.Assessment economics,
            DeliveryCapacityService.Window window) {
        final long started =
                MethodTiming.start(
                        DeliveryAcceptedQuoteService.class,
                        "accept(DeliveryOrderCreationService.CreateRequest,OrderCalculationResult,DeliveryEconomicsService.Assessment,DeliveryCapacityService.Window)");
        try {
            accept(request, price, economics, window, null);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryAcceptedQuoteService.class,
                    "accept(DeliveryOrderCreationService.CreateRequest,OrderCalculationResult,DeliveryEconomicsService.Assessment,DeliveryCapacityService.Window)");
        }
    }

    /** Verifies the reviewed checkout window and applicable versioned road coverage. */
    public void accept(
            DeliveryOrderCreationService.CreateRequest request,
            OrderCalculationResult price,
            DeliveryEconomicsService.Assessment economics,
            DeliveryCapacityService.Window window,
            ZoneLookupService.Offer road) {
        final long started =
                MethodTiming.start(
                        DeliveryAcceptedQuoteService.class,
                        "accept(DeliveryOrderCreationService.CreateRequest,OrderCalculationResult,DeliveryEconomicsService.Assessment,DeliveryCapacityService.Window,ZoneLookupService.Offer)");
        try {
            accept(request, price, economics, window, road, false);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryAcceptedQuoteService.class,
                    "accept(DeliveryOrderCreationService.CreateRequest,OrderCalculationResult,DeliveryEconomicsService.Assessment,DeliveryCapacityService.Window,ZoneLookupService.Offer)");
        }
    }

    /** A verified quote cannot become a guest order, or vice versa. */
    public void accept(
            DeliveryOrderCreationService.CreateRequest request,
            OrderCalculationResult price,
            DeliveryEconomicsService.Assessment economics,
            DeliveryCapacityService.Window window,
            ZoneLookupService.Offer road,
            boolean verified) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryAcceptedQuoteService.class,
                        "accept(DeliveryOrderCreationService.CreateRequest,OrderCalculationResult,DeliveryEconomicsService.Assessment,DeliveryCapacityService.Window,ZoneLookupService.Offer,boolean)");
        try {
            requireEnabled();
            String token = request.acceptedQuoteToken();
            if (token == null || !token.matches("[0-9]{10,12}\\.[A-Za-z0-9_-]{43}"))
                throw new IllegalStateException(
                        "Review the current delivery price before continuing.");
            String[] parts = token.split("\\.", 2);
            long expiry = Long.parseLong(parts[0]);
            long now = Instant.now(clock).getEpochSecond();
            if (expiry <= now || expiry > now + 300)
                throw new IllegalStateException(
                        "This delivery price expired. Review the current price again.");
            String expected =
                    sign(
                            parts[0]
                                    + ":"
                                    + (verified ? "verified:" : "guest:")
                                    + payload(request, price, economics, window, road));
            if (!MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.US_ASCII),
                    parts[1].getBytes(StandardCharsets.US_ASCII))) {
                String otherMode =
                        sign(
                                parts[0]
                                        + ":"
                                        + (verified ? "guest:" : "verified:")
                                        + payload(request, price, economics, window, road));
                if (MessageDigest.isEqual(
                        otherMode.getBytes(StandardCharsets.US_ASCII),
                        parts[1].getBytes(StandardCharsets.US_ASCII)))
                    throw new IllegalStateException(
                            "Your checkout sign-in changed. Sign in again or review a new price.");
                throw new IllegalStateException(
                        "Your delivery details or price changed. Review the updated quote.");
            }
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryAcceptedQuoteService.class,
                    "accept(DeliveryOrderCreationService.CreateRequest,OrderCalculationResult,DeliveryEconomicsService.Assessment,DeliveryCapacityService.Window,ZoneLookupService.Offer,boolean)");
        }
    }

    /**
     * Issues an independent proof for the two keys after the price has been validated.
     *
     * @param expiry expiry of the associated delivery quote in epoch seconds
     * @return one server-generated checkout attempt
     */
    private Attempt issueAttempt(long expiry) {
        final long started =
                MethodTiming.start(DeliveryAcceptedQuoteService.class, "issueAttempt(long)");
        try {
            UUID key = UUID.randomUUID();
            UUID release = UUID.randomUUID();
            return new Attempt(
                    key,
                    release,
                    expiry + "." + sign("delivery-attempt:" + expiry + ":" + key + ":" + release));
        } finally {
            MethodTiming.finish(started, DeliveryAcceptedQuoteService.class, "issueAttempt(long)");
        }
    }

    /**
     * Verifies that the server issued the two keys together and returns the signed deadline.
     *
     * @param key original idempotency key
     * @param release original reservation release key
     * @param proof proof returned by price preview
     * @return the signed epoch-second deadline
     */
    long attemptDeadline(String key, UUID release, String proof) {
        final long started =
                MethodTiming.start(
                        DeliveryAcceptedQuoteService.class, "attemptDeadline(String,UUID,String)");
        try {
            if (key == null
                    || release == null
                    || proof == null
                    || !proof.matches("[0-9]{10,12}\\.[A-Za-z0-9_-]{43}")) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST,
                        "Review the delivery price to start a checkout.");
            }
            var parts = proof.split("\\.", 2);
            String expected = sign("delivery-attempt:" + parts[0] + ":" + key + ":" + release);
            if (!MessageDigest.isEqual(
                    expected.getBytes(StandardCharsets.US_ASCII),
                    parts[1].getBytes(StandardCharsets.US_ASCII))) {
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.BAD_REQUEST,
                        "The previous checkout could not be verified.");
            }
            return Long.parseLong(parts[0]);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryAcceptedQuoteService.class,
                    "attemptDeadline(String,UUID,String)");
        }
    }

    /** Requires enabled. */
    private void requireEnabled() {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryAcceptedQuoteService.class, "requireEnabled()");
        try {
            if (!flags.isDeliveryAcceptedQuote()
                    || !flags.isDeliveryRiderHolds()
                    || !flags.isDeliveryAddressBoundaries())
                throw new IllegalStateException("Delivery quotes are disabled.");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryAcceptedQuoteService.class,
                    "requireEnabled()");
        }
    }

    /**
     * Returns payload information for delivery accepted quote.
     *
     * @param request the request supplied to this method
     * @param price the price supplied to this method
     * @param economics the economics supplied to this method
     * @param window the promised date and start/end times in Asia/Kolkata
     * @return canonical quote payload used to sign and verify the promise
     */
    private static String payload(
            DeliveryOrderCreationService.CreateRequest request,
            OrderCalculationResult price,
            DeliveryEconomicsService.Assessment economics,
            DeliveryCapacityService.Window window,
            ZoneLookupService.Offer road) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryAcceptedQuoteService.class,
                        "payload(DeliveryOrderCreationService.CreateRequest,OrderCalculationResult,DeliveryEconomicsService.Assessment,DeliveryCapacityService.Window,ZoneLookupService.Offer)");
        try {
            var quote = request.quote();
            StringBuilder value = new StringBuilder("delivery-price-v2|");
            append(value, Long.toString(quote.branchId()));
            append(value, Long.toString(request.windowId()));
            append(value, quote.serviceDate().toString());
            if (quote.preferredArrival() != null) {
                append(value, "preferred-arrival");
                append(value, quote.preferredArrival().toString());
            }
            append(value, window.startsAt().toString());
            append(value, window.endsAt().toString());
            if (window.plan() != null) {
                append(value, "order-promise-v1");
                append(value, Long.toString(window.plan().preparationSeconds()));
                append(value, Long.toString(window.plan().transitSeconds()));
            }
            append(value, quote.locality().trim());
            append(value, quote.postalCode());
            append(value, Double.toString(quote.latitude()));
            append(value, Double.toString(quote.longitude()));
            append(value, request.customerName().trim());
            append(value, request.customerPhone());
            append(value, request.addressLine().trim());
            quote.items()
                    .forEach(
                            item -> {
                                append(value, String.valueOf(item.productId()));
                                append(value, String.valueOf(item.quantity()));
                                append(value, String.valueOf(item.weightGrams()));
                            });
            price.items()
                    .forEach(
                            item -> {
                                append(value, String.valueOf(item.product().getId()));
                                append(value, String.valueOf(item.quantity()));
                                append(value, String.valueOf(item.saleMode()));
                                append(value, String.valueOf(item.weightGrams()));
                                append(value, item.unitPrice().toPlainString());
                                append(value, item.taxRate().toPlainString());
                                append(value, item.taxAmount().toPlainString());
                                append(value, item.lineTotal().toPlainString());
                            });
            append(value, price.subtotal().toPlainString());
            append(value, price.taxAmount().toPlainString());
            append(value, price.priorityCharge().toPlainString());
            append(value, price.totalAmount().toPlainString());
            append(value, price.paymentFee().toPlainString());
            append(value, price.paymentFeeTax().toPlainString());
            append(value, price.paymentFeeRate().toPlainString());
            append(value, price.paymentFeeTaxRate().toPlainString());
            append(value, String.valueOf(price.feeConfigurationVersion()));
            append(value, economics.version());
            append(value, economics.fee().toPlainString());
            append(value, economics.contribution().toPlainString());
            if (road != null) {
                if (road.publishedTierPricing()) {
                    append(value, "published-tier-pricing-v1");
                    append(value, Boolean.toString(economics.costsKnown()));
                }
                append(value, road.version().toString());
                append(value, Integer.toString(road.tier()));
                append(value, road.fee().toPlainString());
                append(value, road.minimum().toPlainString());
                append(value, Integer.toString(road.maxRideMins()));
            }
            return value.toString();
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryAcceptedQuoteService.class,
                    "payload(DeliveryOrderCreationService.CreateRequest,OrderCalculationResult,DeliveryEconomicsService.Assessment,DeliveryCapacityService.Window,ZoneLookupService.Offer)");
        }
    }

    /**
     * Appends delivery accepted quote data.
     *
     * @param value the value supplied to this method
     * @param part the part supplied to this method
     */
    private static void append(StringBuilder value, String part) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryAcceptedQuoteService.class, "append(StringBuilder,String)");
        try {
            value.append(part.length()).append(':').append(part);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryAcceptedQuoteService.class,
                    "append(StringBuilder,String)");
        }
    }

    /**
     * Returns sign information for delivery accepted quote.
     *
     * @param message the message supplied to this method
     * @return the value of {@code
     *     Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)))}
     * @throws IllegalStateException when the method rejects the request with {@code Checkout quote
     *     signing key must contain at least 32 characters.}; {@code Delivery quote signing failed.}
     */
    private String sign(String message) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryAcceptedQuoteService.class, "sign(String)");
        try {
            if (signingKey == null || signingKey.length() < 32)
                throw new IllegalStateException(
                        "Checkout quote signing key must contain at least 32 characters.");
            try {
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(
                        new SecretKeySpec(
                                signingKey.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
                return Base64.getUrlEncoder()
                        .withoutPadding()
                        .encodeToString(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
            } catch (GeneralSecurityException exception) {
                throw new IllegalStateException("Delivery quote signing failed.", exception);
            }
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, DeliveryAcceptedQuoteService.class, "sign(String)");
        }
    }
}
