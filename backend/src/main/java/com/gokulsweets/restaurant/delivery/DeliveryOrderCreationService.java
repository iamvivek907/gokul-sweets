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
import com.gokulsweets.restaurant.order.service.CheckoutReservationExpiryProcessor;
import com.gokulsweets.restaurant.order.service.OrderIdempotencyService;
import com.gokulsweets.restaurant.order.service.OrderNumberGenerator;
import com.gokulsweets.restaurant.payment.enums.PaymentStatus;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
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

    @org.springframework.beans.factory.annotation.Autowired
    private com.gokulsweets.restaurant.delivery.topology.RoadTopologySettings roadTopology;

    @org.springframework.beans.factory.annotation.Autowired
    private DeliveryCapacityService capacity;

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

    private final CheckoutReservationExpiryProcessor reservationExpiry;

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
            boolean verified =
                    ownership.requireDeliveryCheckoutIdentity(
                            request.customerPhone(), identityToken);
            if (request.reservationReleaseKey() != null) lockAttempt(idempotencyKey);
            long attemptDeadline =
                    request.reservationReleaseKey() == null
                            ? Long.MAX_VALUE
                            : acceptedQuotes.attemptDeadline(
                                    idempotencyKey,
                                    request.reservationReleaseKey(),
                                    request.attemptProof());
            String fingerprint = fingerprint(request);
            var claim = idempotency.claim(idempotencyKey, fingerprint);
            if (!claim.newRequest()) {
                Order existing = claim.existingOrder();
                if (existing.getFulfillmentType() != FulfillmentType.DELIVERY)
                    throw new IllegalStateException(
                            "This idempotency key belongs to a pickup order.");
                ownership.requireDeliveryRecovery(existing.getId(), identityToken);
                return response(existing.getId());
            }
            if (attemptDeadline <= Instant.now(inventoryClock).getEpochSecond())
                throw new ResponseStatusException(
                        HttpStatus.GONE,
                        "This delivery attempt expired. Review the current price again.");
            // Serialize a new reservation with topology publication and operational tier changes.
            // Existing idempotent orders return before obtaining this lock.
            boolean checkTopology = roadTopology != null && roadTopology.ready();
            var road = checkTopology ? capacity.checkRoad(request.quote()) : null;
            if (checkTopology) jdbc.query("SELECT pg_advisory_xact_lock_shared(4872048)", rs -> {});
            if (checkTopology) {
                if (!riders.lockWindow(request.windowId()))
                    throw new IllegalStateException(
                            "The selected delivery window is no longer available.");
                jdbc.queryForObject(
                        "SELECT id FROM branches WHERE id=? FOR SHARE",
                        Long.class,
                        request.quote().branchId());
            }
            var prepared =
                    checkTopology
                            ? preparation.prepare(
                                    request.quote(),
                                    request.windowId(),
                                    capacity.reservationQuote(request.quote(), road))
                            : preparation.prepare(request.quote(), request.windowId());
            if (prepared.road() == null) {
                acceptedQuotes.accept(
                        request, prepared.price(), prepared.economics(), prepared.window());
            } else {
                acceptedQuotes.accept(
                        request,
                        prepared.price(),
                        prepared.economics(),
                        prepared.window(),
                        prepared.road());
            }
            String holdKey = "delivery-" + digest(idempotencyKey);
            // Preserve the selected promise, including time for preparation and the routed ride.
            // The checkout deadline also fits within the rider hold's 15-minute lifetime.
            LocalDateTime expiresAt = LocalDateTime.now(inventoryClock).plusMinutes(14);
            var latestPayment =
                    DeliveryCapacityService.latestPaymentAt(prepared.window(), prepared.road());
            if (latestPayment.isBefore(expiresAt)) expiresAt = latestPayment;
            boolean held =
                    checkTopology
                            ? riders.hold(
                                    holdKey, fingerprint, request.quote(), request.windowId(), road)
                            : riders.hold(
                                    holdKey, fingerprint, request.quote(), request.windowId());
            if (!held)
                throw new IllegalStateException(
                        "The selected delivery window is no longer available.");
            if (!expiresAt.isAfter(LocalDateTime.now(inventoryClock)))
                throw new IllegalStateException(
                        "Delivery payment time expired. Review the current estimate.");
            var order = new Order();
            order.setOrderNumber(numbers.generate());
            order.setBranch(prepared.validated().branch());
            order.setFulfillmentType(FulfillmentType.DELIVERY);
            order.setDeliveryWindowId(request.windowId());
            order.setDeliveryHoldKey(holdKey);
            if (request.reservationReleaseKey() != null) {
                order.setDeliveryReleaseKeyHash(digest(request.reservationReleaseKey().toString()));
            }
            order.setDeliveryPreferredArrival(request.quote().preferredArrival());
            var plan = prepared.window().plan();
            if (plan != null) {
                var target = plan.earliest();
                if (request.quote().preferredArrival() != null)
                    target =
                            prepared.window()
                                    .serviceDate()
                                    .atTime(request.quote().preferredArrival());
                var readyAt = target.minusSeconds(plan.transitSeconds());
                order.setDeliveryPromiseStart(plan.earliest().toLocalTime());
                order.setDeliveryPromiseEnd(plan.end().toLocalTime());
                order.setDeliveryPrepareAt(readyAt.minusSeconds(plan.preparationSeconds()));
                order.setDeliveryPlannedReadyAt(readyAt);
                order.setDeliveryReadyDeadline(plan.end().minusSeconds(plan.transitSeconds()));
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
            jdbc.update(
                    "INSERT INTO delivery_order_points(order_id,latitude,longitude) VALUES (?,?,?)",
                    saved.getId(),
                    request.quote().latitude(),
                    request.quote().longitude());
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
            ownership.bindNewDeliveryOrder(
                    saved.getId(), request.customerPhone(), identityToken, verified);
            loyalty.reserve(saved, null);
            inventory.synchronizePendingDeliveryOrder(saved, prepared.validated());
            idempotency.linkOrder(idempotencyKey, saved);
            return response(saved.getId());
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
    @Transactional
    public java.util.Optional<Created> recover(
            UUID attemptKey, UUID releaseKey, String identityToken) {
        final long started =
                MethodTiming.start(DeliveryOrderCreationService.class, "recover(UUID,UUID,String)");
        try {
            if (attemptKey == null || releaseKey == null) return java.util.Optional.empty();
            var order = findRecoverableOrder(attemptKey, releaseKey, identityToken);
            if (order.isEmpty()
                    && Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS(SELECT 1 FROM order_idempotency WHERE"
                                            + " idempotency_key=? AND request_hash=?)",
                                    Boolean.class,
                                    attemptKey.toString(),
                                    retiredHash(releaseKey)))) {
                throw new ResponseStatusException(
                        HttpStatus.GONE, "The previous delivery attempt was closed.");
            }
            return order.map(found -> response(found.id()));
        } finally {
            MethodTiming.finish(
                    started, DeliveryOrderCreationService.class, "recover(UUID,UUID,String)");
        }
    }

    /**
     * Retires an unpaid reservation or closes a verified attempt that has not yet created one.
     *
     * @param attemptKey original idempotency key
     * @param releaseKey checkout proof for this order
     * @param attemptProof signed server authorization for these keys and their creation deadline
     * @param identityToken current checkout identity
     */
    @Transactional
    public void retire(
            UUID attemptKey, UUID releaseKey, String attemptProof, String identityToken) {
        final long started =
                MethodTiming.start(
                        DeliveryOrderCreationService.class, "retire(UUID,UUID,String,String)");
        try {
            if (attemptKey == null || releaseKey == null)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "A delivery attempt is required.");
            lockAttempt(attemptKey.toString());
            var order = findRecoverableOrder(attemptKey, releaseKey, identityToken);
            if (order.isEmpty()) {
                long deadline =
                        acceptedQuotes.attemptDeadline(
                                attemptKey.toString(), releaseKey, attemptProof);
                // After the signed deadline, a delayed create cannot acquire a reservation.
                if (deadline <= Instant.now(inventoryClock).getEpochSecond()) return;
                if (!flags.deliveryCheckoutReady())
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "Delivery checkout is unavailable. Try again shortly.");
                String retired = retiredHash(releaseKey);
                if (jdbc.update(
                                """
INSERT INTO order_idempotency(idempotency_key,request_hash,created_at)
VALUES (?,?,CURRENT_TIMESTAMP) ON CONFLICT (idempotency_key) DO NOTHING
""",
                                attemptKey.toString(),
                                retired)
                        == 1) return;
                if (Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "SELECT EXISTS(SELECT 1 FROM order_idempotency WHERE"
                                        + " idempotency_key=? AND request_hash=?)",
                                Boolean.class,
                                attemptKey.toString(),
                                retired))) return;
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Could not resolve the previous delivery attempt.");
            }
            var existing = order.get();
            if (reservationExpiry.abandonDeliveryReservation(existing.number(), releaseKey)) return;
            // The order lock acquired by the release check remains held until this transaction
            // ends.
            var current =
                    jdbc.queryForObject(
                            """
SELECT o.order_status IN ('CANCELLED','PAYMENT_FAILED') AND NOT EXISTS (
  SELECT 1 FROM payments p WHERE p.order_id=o.id AND p.payment_status NOT IN ('FAILED','EXPIRED'))
FROM orders o WHERE o.id=?
""",
                            Boolean.class,
                            existing.id());
            if (!Boolean.TRUE.equals(current)) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "Open the previous order to check its payment first.");
            }
        } finally {
            MethodTiming.finish(
                    started, DeliveryOrderCreationService.class, "retire(UUID,UUID,String,String)");
        }
    }

    /**
     * Serializes creation and retirement until the respective transaction commits.
     *
     * @param key original checkout idempotency key
     */
    private void lockAttempt(String key) {
        final long started =
                MethodTiming.start(DeliveryOrderCreationService.class, "lockAttempt(String)");
        try {
            jdbc.queryForObject(
                    "SELECT pg_advisory_xact_lock(hashtextextended('delivery:' || ?,0))",
                    Object.class,
                    key);
        } finally {
            MethodTiming.finish(started, DeliveryOrderCreationService.class, "lockAttempt(String)");
        }
    }

    /** A delivery attempt's persisted reference, without preloading the mutable order entity. */
    private record ReservationReference(long id, String number) {}

    /**
     * Reads a matched delivery attempt under the existing order's ownership.
     *
     * @param attemptKey original idempotency key
     * @param releaseKey checkout proof for this order
     * @param identityToken current checkout identity
     * @return the matching delivery order if it has committed
     */
    private java.util.Optional<ReservationReference> findRecoverableOrder(
            UUID attemptKey, UUID releaseKey, String identityToken) {
        final long started =
                MethodTiming.start(
                        DeliveryOrderCreationService.class,
                        "findRecoverableOrder(UUID,UUID,String)");
        try {
            var matches =
                    jdbc.query(
                            """
SELECT o.id,o.order_number FROM order_idempotency i JOIN orders o ON o.id=i.order_id
WHERE i.idempotency_key=? AND o.fulfillment_type='DELIVERY' AND o.delivery_release_key_hash=?
""",
                            (rs, row) -> new ReservationReference(rs.getLong(1), rs.getString(2)),
                            attemptKey.toString(),
                            digest(releaseKey.toString()));
            var order = matches.stream().findFirst();
            order.ifPresent(found -> ownership.requireDeliveryRecovery(found.id(), identityToken));
            return order;
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryOrderCreationService.class,
                    "findRecoverableOrder(UUID,UUID,String)");
        }
    }

    /**
     * Returns a key-closure marker that cannot match a hexadecimal order request hash.
     *
     * @param releaseKey checkout proof bound to the marker
     * @return the value stored in the idempotency record
     */
    private static String retiredHash(UUID releaseKey) {
        final long started =
                MethodTiming.start(DeliveryOrderCreationService.class, "retiredHash(UUID)");
        try {
            return "!" + digest(releaseKey.toString()).substring(1);
        } finally {
            MethodTiming.finish(started, DeliveryOrderCreationService.class, "retiredHash(UUID)");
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
            if (quote.preferredArrival() != null) {
                append(canonical, "preferred-arrival");
                append(canonical, quote.preferredArrival().toString());
            }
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
     * Reads the authoritative checkout disposition under the same order lock that guards payment
     * creation. The post-lock read sees a payment that committed while recovery waited.
     *
     * @param orderId the order already created or matched to the current checkout
     * @return the current reservation and payment state
     */
    private Created response(long orderId) {
        final long started =
                MethodTiming.start(DeliveryOrderCreationService.class, "response(long)");
        try {
            jdbc.queryForObject("SELECT id FROM orders WHERE id=? FOR UPDATE", Long.class, orderId);
            return jdbc.queryForObject(
                    """
SELECT o.id,o.order_number,o.branch_id,o.delivery_window_id,o.order_status,o.total_amount,
       o.reservation_expires_at,o.created_at,
       (SELECT p.payment_status FROM payments p WHERE p.order_id=o.id
        ORDER BY p.created_at DESC,p.id DESC LIMIT 1),o.updated_at
FROM orders o WHERE o.id=?
""",
                    (rs, row) -> {
                        var deadline = rs.getObject(7, LocalDateTime.class);
                        var payment = rs.getString(9);
                        return new Created(
                                rs.getLong(1),
                                rs.getString(2),
                                rs.getLong(3),
                                rs.getLong(4),
                                OrderStatus.valueOf(rs.getString(5)),
                                rs.getBigDecimal(6),
                                deadline,
                                rs.getObject(8, LocalDateTime.class),
                                deadline != null
                                        && !deadline.isAfter(LocalDateTime.now(inventoryClock)),
                                payment == null ? null : PaymentStatus.valueOf(payment),
                                rs.getObject(10, LocalDateTime.class));
                    },
                    orderId);
        } finally {
            MethodTiming.finish(started, DeliveryOrderCreationService.class, "response(long)");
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
     * @param attemptProof server-issued proof for release-enabled checkout keys
     */
    public record CreateRequest(
            DeliveryCapacityService.QuoteRequest quote,
            long windowId,
            String customerName,
            String customerPhone,
            String addressLine,
            String acceptedQuoteToken,
            UUID reservationReleaseKey,
            String attemptProof) {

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
                    null,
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
     * @param updatedAt the revision of the reserved order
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
            PaymentStatus paymentStatus,
            LocalDateTime updatedAt) {}
}
