package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.customer.CustomerContactService;
import com.gokulsweets.restaurant.customer.identity.VerifiedOrderOwnership;
import com.gokulsweets.restaurant.inventory.service.OrderInventoryReservationService;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.entity.Order;
import com.gokulsweets.restaurant.order.entity.OrderItem;
import com.gokulsweets.restaurant.order.enums.FulfillmentType;
import com.gokulsweets.restaurant.order.enums.OrderStatus;
import com.gokulsweets.restaurant.order.repository.OrderRepository;
import com.gokulsweets.restaurant.order.service.OrderIdempotencyService;
import com.gokulsweets.restaurant.order.service.OrderNumberGenerator;
import com.gokulsweets.restaurant.payment.enums.PaymentStatus;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Atomic delivery order transaction. Customer entry remains OFF until the delivery checkout flag is
 * enabled.
 */
@Service
@RequiredArgsConstructor
public class DeliveryOrderCreationService {

    private final com.gokulsweets.restaurant.loyalty.LoyaltyService loyalty;

    private final EnhancementProperties flags;

    private final DeliveryOrderPreparationService preparation;

    private final DeliveryAcceptedQuoteService acceptedQuotes;

    private final DeliveryRiderHoldService riders;

    private final OrderInventoryReservationService inventory;

    private final OrderIdempotencyService idempotency;

    private final OrderRepository orders;

    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    private final OrderNumberGenerator numbers;

    private final CustomerContactService contacts;

    private final VerifiedOrderOwnership ownership;

    private final Clock inventoryClock;

    /**
     * Creates delivery order creation data and returns the {@code Created} result.
     *
     * <p>Writes {@code delivery_economics_snapshots}.
     *
     * @param request the request supplied to this method
     * @param idempotencyKey the idempotency key supplied to this method
     * @param identityToken the identity token supplied to this method
     * @return the {@code Created} result
     * @throws IllegalStateException when the method rejects the request with {@code Delivery order
     *     creation is disabled.}; {@code The selected delivery window is no longer available.};
     *     {@code This idempotency key belongs to a pickup order.}
     */
    @Transactional
    public Created create(CreateRequest request, String idempotencyKey, String identityToken) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryOrderCreationService.class, "create(CreateRequest,String,String)");
        try {
            if (!flags.deliveryCheckoutReady())
                throw new IllegalStateException("Delivery order creation is disabled.");
            validate(request);
            ownership.requireCheckoutIdentity(request.customerPhone(), identityToken);
            String fingerprint = fingerprint(request);
            var claim = idempotency.claim(idempotencyKey, fingerprint);
            if (!claim.newRequest()) {
                Order existing = claim.existingOrder();
                if (existing.getFulfillmentType() != FulfillmentType.DELIVERY)
                    throw new IllegalStateException(
                            "This idempotency key belongs to a pickup order.");
                ownership.requireCheckoutReplay(existing.getId(), identityToken);
                return response(existing);
            }
            var prepared = preparation.prepare(request.quote(), request.windowId());
            acceptedQuotes.accept(request, prepared.price(), prepared.economics());
            String holdKey = "delivery-" + digest(idempotencyKey);
            // The 14-minute checkout deadline fits inside the server's 15-minute rider hold.
            LocalDateTime expiresAt = LocalDateTime.now(inventoryClock).plusMinutes(14);
            if (!riders.hold(holdKey, fingerprint, request.quote(), request.windowId()))
                throw new IllegalStateException(
                        "The selected delivery window is no longer available.");
            var order = new Order();
            order.setOrderNumber(numbers.generate());
            order.setBranch(prepared.validated().branch());
            order.setFulfillmentType(FulfillmentType.DELIVERY);
            order.setDeliveryWindowId(request.windowId());
            order.setDeliveryHoldKey(holdKey);
            if (request.reservationReleaseKey() != null) {
                order.setDeliveryReleaseKeyHash(digest(request.reservationReleaseKey().toString()));
            }
            order.setDeliveryAddressLine(request.addressLine().trim());
            order.setDeliveryLocality(request.quote().locality().trim());
            order.setDeliveryPostalCode(request.quote().postalCode());
            order.setCustomerName(request.customerName().trim());
            order.setCustomerPhone(request.customerPhone());
            String normalizedPhone = contacts.normalizeIndianMobile(request.customerPhone());
            order.setCustomerPhoneNormalized(normalizedPhone);
            order.setCustomerContact(
                    contacts.resolveGuestContact(normalizedPhone, request.customerName()));
            order.setSubtotal(prepared.price().subtotal());
            order.setTaxAmount(prepared.price().taxAmount());
            order.setPaymentFee(prepared.price().paymentFee());
            order.setPaymentFeeTax(prepared.price().paymentFeeTax());
            order.setPaymentFeeRate(prepared.price().paymentFeeRate());
            order.setPaymentFeeTaxRate(prepared.price().paymentFeeTaxRate());
            order.setPriorityCharge(prepared.price().priorityCharge());
            order.setDeliveryFee(prepared.economics().fee());
            order.setTotalAmount(prepared.price().totalAmount().add(prepared.economics().fee()));
            order.setOrderStatus(OrderStatus.PENDING_PAYMENT);
            order.setReservationExpiresAt(expiresAt);
            for (var calculated : prepared.price().items()) {
                var item = new OrderItem();
                item.setProduct(calculated.product());
                item.setProductName(calculated.product().getName());
                item.setQuantity(calculated.quantity());
                item.setSaleMode(calculated.saleMode());
                item.setWeightGrams(calculated.weightGrams());
                item.setUnitPrice(calculated.unitPrice());
                item.setTaxRate(calculated.taxRate());
                item.setTaxAmount(calculated.taxAmount());
                item.setLineTotal(calculated.lineTotal());
                order.addItem(item);
            }
            Order saved = orders.saveAndFlush(order);
            if (flags.isDeliveryEconomics()) {
                var e = prepared.economics();
                jdbc.update(
                        """
INSERT INTO delivery_economics_snapshots (order_id, version, food_cost, packaging_cost,
    labour_cost, waste_cost, payment_cost, journey_cost, remedy_cost, delivery_fee, contribution)
VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
""",
                        saved.getId(),
                        e.version(),
                        e.foodCost(),
                        e.packagingCost(),
                        e.labourCost(),
                        e.wasteCost(),
                        e.paymentCost(),
                        e.journeyCost(),
                        e.remedyCost(),
                        e.fee(),
                        e.contribution());
            }
            ownership.bindNewOrder(saved.getId(), request.customerPhone(), identityToken);
            loyalty.reserve(saved, null);
            inventory.synchronizePendingDeliveryOrder(saved, prepared.validated());
            idempotency.linkOrder(idempotencyKey, saved);
            return response(saved);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryOrderCreationService.class,
                    "create(CreateRequest,String,String)");
        }
    }

    /**
     * Recovers an order created by an earlier request from the same checkout tab. A lookup never
     * creates a reservation and requires both independent keys and checkout ownership.
     *
     * @param attemptKey the UUID supplied as the original idempotency key
     * @param releaseKey proof bound to the delivery reservation at creation
     * @param identityToken current verified checkout identity, when required
     * @return the existing reservation or an empty result while no match is committed
     */
    @Transactional(readOnly = true)
    public java.util.Optional<Created> recover(
            UUID attemptKey, UUID releaseKey, String identityToken) {
        final long started =
                MethodTiming.start(DeliveryOrderCreationService.class, "recover(UUID,UUID,String)");
        try {
            if (attemptKey == null || releaseKey == null) return java.util.Optional.empty();
            var ids =
                    jdbc.queryForList(
                            """
SELECT o.id FROM order_idempotency i JOIN orders o ON o.id=i.order_id
WHERE i.idempotency_key=? AND o.fulfillment_type='DELIVERY' AND o.delivery_release_key_hash=?
""",
                            Long.class,
                            attemptKey.toString(),
                            digest(releaseKey.toString()));
            return ids.stream()
                    .findFirst()
                    .flatMap(orders::findById)
                    .map(
                            order -> {
                                ownership.requireCheckoutReplay(order.getId(), identityToken);
                                return response(order);
                            });
        } finally {
            MethodTiming.finish(
                    started, DeliveryOrderCreationService.class, "recover(UUID,UUID,String)");
        }
    }

    /**
     * Validates delivery order creation data.
     *
     * @param request the request supplied to this method
     * @throws IllegalArgumentException when the method rejects the request with {@code Complete
     *     delivery order details are required.}
     */
    static void validate(CreateRequest request) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryOrderCreationService.class, "validate(CreateRequest)");
        try {
            if (request == null
                    || request.quote() == null
                    || request.windowId() <= 0
                    || request.quote().branchId() <= 0
                    || request.quote().serviceDate() == null
                    || request.quote().locality() == null
                    || request.quote().postalCode() == null
                    || request.quote().locality().trim().length() < 2
                    || request.quote().locality().trim().length() > 120
                    || !request.quote().postalCode().matches("[0-9]{6}")
                    || request.quote().items() == null
                    || request.quote().items().isEmpty()
                    || request.quote().items().size() > 50
                    || request.quote().items().stream()
                            .anyMatch(
                                    item ->
                                            item == null
                                                    || item.productId() == null
                                                    || item.productId() <= 0)
                    || request.quote().latitude() == null
                    || request.quote().longitude() == null
                    || !Double.isFinite(request.quote().latitude())
                    || !Double.isFinite(request.quote().longitude())
                    || Math.abs(request.quote().latitude()) > 90
                    || Math.abs(request.quote().longitude()) > 180
                    || request.customerName() == null
                    || request.customerName().trim().length() < 2
                    || request.customerName().trim().length() > 150
                    || request.customerPhone() == null
                    || !request.customerPhone().matches("[6-9][0-9]{9}")
                    || request.addressLine() == null
                    || request.addressLine().isBlank()
                    || request.addressLine().trim().length() > 300
                    || (request.reservationReleaseKey() != null
                            && (request.reservationReleaseKey().version() != 4
                                    || request.reservationReleaseKey().variant() != 2)))
                throw new IllegalArgumentException("Complete delivery order details are required.");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryOrderCreationService.class,
                    "validate(CreateRequest)");
        }
    }

    /**
     * Returns fingerprint information for delivery order creation.
     *
     * @param request the request supplied to this method
     * @return the value of {@code digest(canonical.toString())}
     */
    private static String fingerprint(CreateRequest request) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryOrderCreationService.class, "fingerprint(CreateRequest)");
        try {
            StringBuilder canonical = new StringBuilder("delivery-v1|");
            var quote = request.quote();
            append(canonical, String.valueOf(quote.branchId()));
            append(canonical, String.valueOf(request.windowId()));
            append(canonical, quote.serviceDate().toString());
            append(canonical, quote.locality().trim());
            append(canonical, quote.postalCode());
            append(canonical, String.valueOf(quote.latitude()));
            append(canonical, String.valueOf(quote.longitude()));
            append(canonical, request.customerName().trim());
            append(canonical, request.customerPhone());
            append(canonical, request.addressLine().trim());
            quote.items().stream()
                    .sorted(
                            Comparator.comparing(
                                    item -> item.productId() == null ? -1L : item.productId()))
                    .forEach(
                            item -> {
                                append(canonical, String.valueOf(item.productId()));
                                append(canonical, String.valueOf(item.quantity()));
                                append(canonical, String.valueOf(item.weightGrams()));
                            });
            if (request.reservationReleaseKey() != null) {
                append(canonical, request.reservationReleaseKey().toString());
            }
            return digest(canonical.toString());
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryOrderCreationService.class,
                    "fingerprint(CreateRequest)");
        }
    }

    /**
     * Appends delivery order creation data.
     *
     * @param value the value supplied to this method
     * @param part the part supplied to this method
     */
    private static void append(StringBuilder value, String part) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryOrderCreationService.class, "append(StringBuilder,String)");
        try {
            value.append(part.length()).append(':').append(part);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryOrderCreationService.class,
                    "append(StringBuilder,String)");
        }
    }

    /**
     * Returns the SHA-256 digest of the supplied value as hexadecimal text.
     *
     * @param value the value supplied to this method
     * @return the {@code String} result
     * @throws IllegalStateException when the method rejects the request with {@code SHA-256 is
     *     unavailable.}
     */
    public static String digest(String value) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryOrderCreationService.class, "digest(String)");
        try {
            try {
                return HexFormat.of()
                        .formatHex(
                                MessageDigest.getInstance("SHA-256")
                                        .digest(value.getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException exception) {
                throw new IllegalStateException("SHA-256 is unavailable.", exception);
            }
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryOrderCreationService.class,
                    "digest(String)");
        }
    }

    /**
     * Returns response information for delivery order creation.
     *
     * @param order the order supplied to this method
     * @return the {@code Created} result
     */
    private Created response(Order order) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryOrderCreationService.class, "response(Order)");
        try {
            var statuses =
                    jdbc.queryForList(
                            "SELECT payment_status FROM payments WHERE order_id=? ORDER BY"
                                    + " created_at DESC,id DESC LIMIT 1",
                            String.class,
                            order.getId());
            return new Created(
                    order.getId(),
                    order.getOrderNumber(),
                    order.getBranch().getId(),
                    order.getDeliveryWindowId(),
                    order.getOrderStatus(),
                    order.getTotalAmount(),
                    order.getReservationExpiresAt(),
                    order.getCreatedAt(),
                    order.getReservationExpiresAt() != null
                            && !order.getReservationExpiresAt()
                                    .isAfter(LocalDateTime.now(inventoryClock)),
                    statuses.isEmpty() ? null : PaymentStatus.valueOf(statuses.getFirst()));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryOrderCreationService.class,
                    "response(Order)");
        }
    }

    /**
     * Immutable create request data contract.
     *
     * @param quote the quote
     * @param windowId the window id
     * @param customerName the customer name
     * @param customerPhone the customer phone
     * @param addressLine the address line
     * @param acceptedQuoteToken the accepted quote token
     * @param reservationReleaseKey optional checkout-scoped key for releasing an unpaid hold
     */
    public record CreateRequest(
            DeliveryCapacityService.QuoteRequest quote,
            long windowId,
            String customerName,
            String customerPhone,
            String addressLine,
            String acceptedQuoteToken,
            UUID reservationReleaseKey) {

        /**
         * Builds a delivery draft without an early-release key for compatible callers.
         *
         * @param quote the quoted cart and area
         * @param windowId the selected delivery window
         * @param customerName the checkout contact name
         * @param customerPhone the checkout contact phone
         * @param addressLine the delivery address
         * @param acceptedQuoteToken the accepted quote token
         */
        public CreateRequest(
                DeliveryCapacityService.QuoteRequest quote,
                long windowId,
                String customerName,
                String customerPhone,
                String addressLine,
                String acceptedQuoteToken) {
            this(
                    quote,
                    windowId,
                    customerName,
                    customerPhone,
                    addressLine,
                    acceptedQuoteToken,
                    null);
        }
    }

    /**
     * Immutable created data contract.
     *
     * @param id the id
     * @param orderNumber the order number
     * @param branchId the branch id
     * @param windowId the window id
     * @param orderStatus the order status
     * @param totalAmount the total amount
     * @param reservationExpiresAt the reservation expires at
     * @param createdAt the created at
     * @param reservationExpired whether the checkout deadline has passed on the server
     * @param paymentStatus status of the latest payment attempt, if one exists
     */
    public record Created(
            Long id,
            String orderNumber,
            Long branchId,
            Long windowId,
            OrderStatus orderStatus,
            java.math.BigDecimal totalAmount,
            LocalDateTime reservationExpiresAt,
            LocalDateTime createdAt,
            boolean reservationExpired,
            PaymentStatus paymentStatus) {}
}
