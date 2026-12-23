package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

import com.gokulsweets.restaurant.branch.Branch;
import com.gokulsweets.restaurant.branchproduct.BranchProduct;
import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.customer.CustomerContactService;
import com.gokulsweets.restaurant.customer.identity.VerifiedOrderOwnership;
import com.gokulsweets.restaurant.inventory.service.OrderInventoryReservationService;
import com.gokulsweets.restaurant.order.dto.CreateOrderItemRequest;
import com.gokulsweets.restaurant.order.entity.Order;
import com.gokulsweets.restaurant.order.enums.FulfillmentType;
import com.gokulsweets.restaurant.order.enums.OrderStatus;
import com.gokulsweets.restaurant.order.enums.PreparationEligibilityStatus;
import com.gokulsweets.restaurant.order.repository.OrderRepository;
import com.gokulsweets.restaurant.order.service.CheckoutReservationExpiryProcessor;
import com.gokulsweets.restaurant.order.service.OrderCalculationService;
import com.gokulsweets.restaurant.order.service.OrderIdempotencyService;
import com.gokulsweets.restaurant.order.service.OrderNumberGenerator;
import com.gokulsweets.restaurant.order.service.PreparationEligibilityService;
import com.gokulsweets.restaurant.order.service.model.ValidatedOrderData;
import com.gokulsweets.restaurant.order.service.model.ValidatedOrderItem;
import com.gokulsweets.restaurant.payment.enums.PaymentProviderType;
import com.gokulsweets.restaurant.payment.enums.PaymentStatus;
import com.gokulsweets.restaurant.payment.service.PaymentService;
import com.gokulsweets.restaurant.printing.dto.PrintAgentClaimResponse;
import com.gokulsweets.restaurant.product.Product;
import com.gokulsweets.restaurant.product.ProductSaleMode;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

@SpringBootTest
@TestPropertySource(properties = "gokul.checkout.guest-enabled=true")
@Transactional
class DeliveryOrderCreationIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;
    @Autowired OrderRepository orders;
    @Autowired OrderIdempotencyService idempotency;
    @Autowired OrderNumberGenerator numbers;
    @Autowired PreparationEligibilityService preparationEligibility;
    @Autowired DeliveryOrderWindowLookup deliveryWindows;
    @Autowired DeliveryPreparationQueue deliveryQueue;
    @Autowired tools.jackson.databind.ObjectMapper json;
    @Autowired DeliveryOrderCreationService deliveryOrders;
    @Autowired PaymentService paymentService;
    @Autowired CheckoutReservationExpiryProcessor reservationExpiry;
    @Autowired PlatformTransactionManager transactionManager;

    private static EnhancementProperties flagsForEconomics() {
        return new EnhancementProperties();
    }

    @Test
    void retryReturnsSameOrderWithOneRiderAndInventoryReservation() {
        Clock ist = Clock.system(ZoneId.of("Asia/Kolkata"));
        String key = UUID.randomUUID().toString().substring(0, 8);
        Long branchId =
                jdbc.queryForObject(
                        "INSERT INTO branches(code, name) VALUES (?, ?) RETURNING id",
                        Long.class,
                        "DCO-" + key,
                        "Delivery " + key);
        Long categoryId =
                jdbc.queryForObject(
                        "INSERT INTO categories(code, name) VALUES (?, ?) RETURNING id",
                        Long.class,
                        "DCO-C-" + key,
                        "Category " + key);
        Long productId =
                jdbc.queryForObject(
                        """
INSERT INTO products(code, category_id, name, base_price) VALUES (?, ?, 'Sweet', 100)
RETURNING id
""",
                        Long.class,
                        "DCO-P-" + key,
                        categoryId);
        Long branchProductId =
                jdbc.queryForObject(
                        """
INSERT INTO branch_products(branch_id, product_id) VALUES (?, ?) RETURNING id
""",
                        Long.class,
                        branchId,
                        productId);
        Long zoneId =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_zones(branch_id, locality_key, postal_code, opens_at, closes_at, active, rider_paused)
VALUES (?, 'hazratganj', '226001', '10:00', '20:00', true, false) RETURNING id
""",
                        Long.class,
                        branchId);
        LocalDate date = LocalDate.now(ist).plusDays(1);
        Long windowId =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_capacity_windows(zone_id, service_date, starts_at, ends_at, rider_capacity, paused)
VALUES (?, ?, '11:00', '12:00', 1, false) RETURNING id
""",
                        Long.class,
                        zoneId,
                        date);
        var branch = em.find(Branch.class, branchId);
        var product = em.find(Product.class, productId);
        var branchProduct = em.find(BranchProduct.class, branchProductId);
        var items = List.of(new CreateOrderItemRequest(productId, 1, null));
        var quote =
                new DeliveryCapacityService.QuoteRequest(
                        branchId,
                        "Hazratganj",
                        "226001",
                        date,
                        items,
                        26.85,
                        80.94,
                        LocalTime.of(11, 45));
        var window =
                new DeliveryCapacityService.Window(
                        windowId,
                        zoneId,
                        date,
                        LocalTime.of(11, 0),
                        LocalTime.of(12, 0),
                        1,
                        0,
                        false);
        var validated =
                new ValidatedOrderData(
                        branch,
                        null,
                        null,
                        List.of(
                                new ValidatedOrderItem(
                                        product, branchProduct, ProductSaleMode.UNIT, 1, null)));
        var prepared =
                new DeliveryOrderPreparationService.Prepared(
                        validated,
                        new OrderCalculationService().calculateDelivery(validated.items()),
                        window,
                        new DeliveryEconomicsService(
                                        flagsForEconomics(),
                                        java.time.Clock.system(java.time.ZoneId.of("Asia/Kolkata")))
                                .assess(
                                        new OrderCalculationService()
                                                .calculateDelivery(validated.items())));
        var preparation = mock(DeliveryOrderPreparationService.class);
        when(preparation.prepare(quote, windowId)).thenReturn(prepared);
        var capacity = mock(DeliveryCapacityService.class);
        when(capacity.enabled()).thenReturn(true);
        when(capacity.reservationQuote(quote, null))
                .thenReturn(
                        new DeliveryCapacityService.Quote(List.of(window), false, "Provisional"));
        var flags = new EnhancementProperties();
        flags.setDeliveryRiderHolds(true);
        flags.setDeliveryAddressBoundaries(true);
        flags.setDeliveryAcceptedQuote(true);
        flags.setDeliveryCheckout(true);
        flags.setDeliveryCapacity(true);
        flags.setDeliveryZones(true);
        flags.setDeliveryLocalityCheck(true);
        flags.setCustomerConsentControls(true);
        flags.setCustomerOtpIdentity(true);
        var rider = new DeliveryRiderHoldService(flags, capacity, jdbc, ist);
        var inventory = mock(OrderInventoryReservationService.class);
        var contacts = mock(CustomerContactService.class);
        var ownership = mock(VerifiedOrderOwnership.class);
        var accepted = new DeliveryAcceptedQuoteService(flags, preparation, ist);
        ReflectionTestUtils.setField(
                accepted, "signingKey", "delivery-quote-test-signing-key-at-least-32-characters");
        var payments = mock(com.gokulsweets.restaurant.payment.repository.PaymentRepository.class);
        var expiry =
                new com.gokulsweets.restaurant.order.service.CheckoutReservationExpiryProcessor(
                        orders,
                        payments,
                        mock(
                                com.gokulsweets.restaurant.pickup.service
                                        .PickupSlotReservationService.class),
                        inventory,
                        rider);
        var service =
                new DeliveryOrderCreationService(
                        mock(com.gokulsweets.restaurant.loyalty.LoyaltyService.class),
                        flags,
                        preparation,
                        accepted,
                        rider,
                        inventory,
                        idempotency,
                        orders,
                        jdbc,
                        numbers,
                        contacts,
                        ownership,
                        ist,
                        expiry);
        var draft =
                new DeliveryOrderCreationService.CreateRequest(
                        quote, windowId, "Customer", "9999999999", "12 Main Road", null);
        var offer = accepted.preview(draft);
        UUID releaseKey = offer.attempt().releaseKey();
        var request =
                new DeliveryOrderCreationService.CreateRequest(
                        quote,
                        windowId,
                        "Customer",
                        "9999999999",
                        "12 Main Road",
                        offer.token(),
                        releaseKey,
                        offer.attempt().proof());
        UUID attemptKey = offer.attempt().idempotencyKey();
        String idempotencyKey = attemptKey.toString();

        var rescheduled =
                new DeliveryCapacityService.Window(
                        windowId,
                        zoneId,
                        date,
                        LocalTime.of(11, 30),
                        LocalTime.of(12, 30),
                        1,
                        0,
                        false);
        assertThatThrownBy(
                        () ->
                                accepted.accept(
                                        request,
                                        prepared.price(),
                                        prepared.economics(),
                                        rescheduled))
                .hasMessageContaining("Review the updated quote");

        var nearOpening =
                java.time.Clock.fixed(
                        date.atTime(10, 58).atZone(ist.getZone()).toInstant(), ist.getZone());
        var nearOpeningPreparation = mock(DeliveryOrderPreparationService.class);
        when(nearOpeningPreparation.prepare(quote, windowId)).thenReturn(prepared);
        var closingQuote =
                new DeliveryAcceptedQuoteService(flags, nearOpeningPreparation, nearOpening);
        ReflectionTestUtils.setField(
                closingQuote,
                "signingKey",
                "delivery-quote-test-signing-key-at-least-32-characters");
        assertThat(closingQuote.preview(draft).expiresAt())
                .isEqualTo(date.atTime(11, 0).atZone(ist.getZone()).toInstant().toString());

        var first = service.create(request, idempotencyKey, null);
        var retry = service.create(request, idempotencyKey, null);

        assertThat(retry.orderNumber()).isEqualTo(first.orderNumber());
        assertThat(retry.reservationExpired()).isFalse();
        assertThat(service.recover(attemptKey, releaseKey, null)).contains(first);
        assertThat(service.recover(attemptKey, UUID.randomUUID(), null)).isEmpty();
        doThrow(new org.springframework.security.access.AccessDeniedException("Different account"))
                .when(ownership)
                .requireDeliveryRecovery(first.id(), "other-session");
        assertThatThrownBy(() -> service.recover(attemptKey, releaseKey, "other-session"))
                .hasMessageContaining("Different account");
        assertThatThrownBy(() -> service.create(request, idempotencyKey, "other-session"))
                .hasMessageContaining("Different account");
        assertThat(service.recover(UUID.randomUUID(), releaseKey, null)).isEmpty();
        assertThat(first.totalAmount()).isEqualByComparingTo(new BigDecimal("100.00"));
        assertThat(first.id()).isPositive();
        assertThat(first.branchId()).isEqualTo(branchId);
        assertThat(first.windowId()).isEqualTo(windowId);
        assertThat(first.orderStatus())
                .isEqualTo(com.gokulsweets.restaurant.order.enums.OrderStatus.PENDING_PAYMENT);
        assertThat(first.createdAt()).isNotNull();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT reserved_count FROM delivery_capacity_windows WHERE id = ?",
                                Integer.class,
                                windowId))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM orders WHERE order_number = ?",
                                Integer.class,
                                first.orderNumber()))
                .isEqualTo(1);
        var saved = orders.findByOrderNumber(first.orderNumber()).orElseThrow();
        assertThat(saved.getFulfillmentType()).isEqualTo(FulfillmentType.DELIVERY);
        assertThat(saved.getDeliveryReleaseKeyHash())
                .isEqualTo(DeliveryOrderCreationService.digest(releaseKey.toString()))
                .isNotEqualTo(releaseKey.toString());
        assertThat(saved.getDeliveryPreferredArrival()).isEqualTo(LocalTime.of(11, 45));
        assertThat(
                        jdbc.queryForObject(
                                        "SELECT delivery_preferred_arrival FROM orders WHERE id ="
                                                + " ?",
                                        java.sql.Time.class,
                                        saved.getId())
                                .toLocalTime())
                .isEqualTo(LocalTime.of(11, 45));
        assertThat(saved.getPickupSlot()).isNull();
        assertThat(saved.getItems()).hasSize(1);
        var kitchenWindow = deliveryWindows.require(saved);
        assertThat(kitchenWindow.date()).isEqualTo(date);
        assertThat(kitchenWindow.start()).isEqualTo(LocalTime.of(11, 0));
        assertThat(kitchenWindow.end()).isEqualTo(LocalTime.of(12, 0));
        var foreignBranch = new Branch();
        foreignBranch.setId(branchId + 999);
        var wrongBranchOrder = new Order();
        wrongBranchOrder.setBranch(foreignBranch);
        wrongBranchOrder.setFulfillmentType(FulfillmentType.DELIVERY);
        wrongBranchOrder.setDeliveryWindowId(windowId);
        assertThatThrownBy(() -> deliveryWindows.require(wrongBranchOrder))
                .isInstanceOf(IllegalStateException.class);
        verify(inventory, times(1)).synchronizePendingDeliveryOrder(eq(saved), any());
        verify(preparation, times(2)).prepare(quote, windowId);

        expiry.abandonDeliveryReservation(first.orderNumber(), UUID.randomUUID());
        assertThat(saved.getOrderStatus())
                .isEqualTo(com.gokulsweets.restaurant.order.enums.OrderStatus.PENDING_PAYMENT);
        when(payments.existsByOrderId(saved.getId())).thenReturn(true);
        expiry.abandonDeliveryReservation(first.orderNumber(), releaseKey);
        assertThat(saved.getOrderStatus())
                .isEqualTo(com.gokulsweets.restaurant.order.enums.OrderStatus.PENDING_PAYMENT);
        verify(inventory, never()).releasePendingOrderHolds(any(), any());

        var deadline = saved.getReservationExpiresAt();
        jdbc.update(
                "UPDATE orders SET reservation_expires_at=? WHERE id=?",
                LocalDateTime.now(ist).minusMinutes(1),
                saved.getId());
        assertThat(saved.getReservationExpiresAt()).isEqualTo(deadline);
        Long paymentId =
                jdbc.queryForObject(
                        "INSERT INTO payments(order_id,provider,amount,payment_status) VALUES"
                                + " (?,'RAZORPAY',100,'PENDING') RETURNING id",
                        Long.class,
                        saved.getId());
        assertThat(service.recover(attemptKey, releaseKey, null))
                .hasValueSatisfying(
                        recovered -> {
                            assertThat(recovered.reservationExpired()).isTrue();
                            assertThat(recovered.paymentStatus())
                                    .isEqualTo(
                                            com.gokulsweets.restaurant.payment.enums.PaymentStatus
                                                    .PENDING);
                        });
        assertThatThrownBy(
                        () -> service.retire(attemptKey, releaseKey, offer.attempt().proof(), null))
                .hasMessageContaining("payment first");
        jdbc.update("DELETE FROM payments WHERE id=?", paymentId);
        jdbc.update(
                "UPDATE orders SET reservation_expires_at=? WHERE id=?", deadline, saved.getId());

        // The paid-order transition uses the selected IST rider window rather than a pickup slot.
        saved.setOrderStatus(OrderStatus.CONFIRMED);
        orders.saveAndFlush(saved);
        assertThat(preparationEligibility.evaluate(saved, date.atTime(9, 59)).status())
                .isEqualTo(PreparationEligibilityStatus.SCHEDULED);
        assertThat(preparationEligibility.evaluate(saved, date.atTime(10, 0)).status())
                .isEqualTo(PreparationEligibilityStatus.ELIGIBLE);
        assertThat(preparationEligibility.evaluate(saved, date.atTime(11, 0)).status())
                .isEqualTo(PreparationEligibilityStatus.OVERDUE);
        assertThat(deliveryQueue.confirmed(branchId)).isEqualTo(1);
        assertThat(deliveryQueue.eligible(branchId, date.atTime(9, 59), 10)).isEmpty();
        assertThat(deliveryQueue.eligibleCount(branchId, date.atTime(9, 59))).isZero();
        assertThat(deliveryQueue.eligible(branchId, date.atTime(10, 0), 10))
                .extracting(Order::getId)
                .containsExactly(saved.getId());
        assertThat(deliveryQueue.eligibleCount(branchId, date.atTime(10, 0))).isEqualTo(1);
        assertThat(deliveryQueue.overdueCount(branchId, date.atTime(10, 0))).isZero();
        assertThat(deliveryQueue.overdueCount(branchId, date.atTime(11, 0))).isEqualTo(1);
        assertThat(deliveryQueue.eligible(branchId + 999, date.atTime(11, 0), 10)).isEmpty();

        // External printer-agent contract: delivery has its own IST window; never invent a pickup
        // slot.
        var printPayload =
                new PrintAgentClaimResponse.KotPayload(
                        1L,
                        "KOT-1",
                        saved.getOrderNumber(),
                        saved.getCustomerOrderNumber(),
                        branch.getName(),
                        branch.getAddress(),
                        null,
                        null,
                        null,
                        null,
                        "Kitchen",
                        date.atTime(10, 0),
                        List.of(new PrintAgentClaimResponse.Item("Sweet", 1, 0)),
                        FulfillmentType.DELIVERY,
                        kitchenWindow.date(),
                        kitchenWindow.start(),
                        kitchenWindow.end());
        String printJson = json.writeValueAsString(printPayload);
        assertThat(printJson)
                .contains("\"fulfillmentType\":\"DELIVERY\"")
                .contains("\"deliveryDate\":\"" + date + "\"")
                .doesNotContain("\"pickupDate\":\"" + date + "\"");

        // The same occupied rider window may contain a narrower, order-specific arrival promise.
        saved.setDeliveryPromiseStart(LocalTime.of(11, 35));
        saved.setDeliveryPromiseEnd(LocalTime.of(11, 55));
        saved.setDeliveryPrepareAt(date.atTime(11, 10));
        saved.setDeliveryPlannedReadyAt(date.atTime(11, 25));
        saved.setDeliveryReadyDeadline(date.atTime(11, 45));
        orders.saveAndFlush(saved);
        var promised = deliveryWindows.require(saved);
        assertThat(promised.start()).isEqualTo(LocalTime.of(11, 35));
        assertThat(promised.end()).isEqualTo(LocalTime.of(11, 55));
        assertThat(preparationEligibility.evaluate(saved, date.atTime(11, 9)).status())
                .isEqualTo(PreparationEligibilityStatus.SCHEDULED);
        assertThat(preparationEligibility.evaluate(saved, date.atTime(11, 10)).status())
                .isEqualTo(PreparationEligibilityStatus.ELIGIBLE);
        assertThat(deliveryQueue.eligibleCount(branchId, date.atTime(11, 9))).isZero();
        assertThat(deliveryQueue.eligibleCount(branchId, date.atTime(11, 10))).isEqualTo(1);
        assertThat(deliveryQueue.overdueCount(branchId, date.atTime(11, 24))).isZero();
        assertThat(deliveryQueue.overdueCount(branchId, date.atTime(11, 25))).isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT reserved_count FROM delivery_capacity_windows WHERE id=?",
                                Integer.class,
                                windowId))
                .isEqualTo(1);

        when(payments.existsByOrderId(saved.getId())).thenReturn(false);
        expiry.abandonDeliveryReservation(first.orderNumber(), releaseKey);
        assertThat(saved.getOrderStatus())
                .isEqualTo(com.gokulsweets.restaurant.order.enums.OrderStatus.CONFIRMED);
        saved.setOrderStatus(com.gokulsweets.restaurant.order.enums.OrderStatus.PENDING_PAYMENT);
        saved.setReservationExpiresAt(LocalDateTime.now(ist).minusMinutes(1));
        orders.saveAndFlush(saved);
        assertThat(expiry.expireReservation(first.orderNumber())).isTrue();
        assertThat(expiry.expireReservation(first.orderNumber())).isFalse();
        assertThat(service.recover(attemptKey, releaseKey, null))
                .hasValueSatisfying(
                        recovered -> {
                            assertThat(recovered.reservationExpired()).isTrue();
                            assertThat(recovered.orderStatus())
                                    .isEqualTo(
                                            com.gokulsweets.restaurant.order.enums.OrderStatus
                                                    .CANCELLED);
                        });
        service.retire(attemptKey, releaseKey, offer.attempt().proof(), null);
        var expiredRetry = service.create(request, idempotencyKey, null);
        assertThat(expiredRetry.orderNumber()).isEqualTo(first.orderNumber());
        assertThat(expiredRetry.reservationExpired()).isTrue();
        assertThat(expiredRetry.orderStatus())
                .isEqualTo(com.gokulsweets.restaurant.order.enums.OrderStatus.CANCELLED);
        assertThat(saved.getDeliveryReleaseKeyHash()).isNotNull();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT reserved_count FROM delivery_capacity_windows WHERE id=?",
                                Integer.class,
                                windowId))
                .isZero();
        verify(inventory)
                .releasePendingOrderHolds(first.orderNumber(), "Checkout reservation expired.");

        var retiredOffer = accepted.preview(draft);
        var retired = retiredOffer.attempt();
        UUID unrelatedKey = UUID.randomUUID();
        assertThatThrownBy(
                        () ->
                                service.retire(
                                        unrelatedKey, releaseKey, offer.attempt().proof(), null))
                .hasMessageContaining("could not be verified");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM order_idempotency WHERE idempotency_key=?",
                                Integer.class,
                                unrelatedKey.toString()))
                .isZero();
        service.retire(retired.idempotencyKey(), retired.releaseKey(), retired.proof(), null);
        service.retire(retired.idempotencyKey(), retired.releaseKey(), retired.proof(), null);
        var retiredRequest =
                new DeliveryOrderCreationService.CreateRequest(
                        quote,
                        windowId,
                        "Customer",
                        "9999999999",
                        "12 Main Road",
                        retiredOffer.token(),
                        retired.releaseKey(),
                        retired.proof());
        assertThatThrownBy(
                        () ->
                                service.create(
                                        retiredRequest, retired.idempotencyKey().toString(), null))
                .hasMessageContaining("already used");
        assertThatThrownBy(
                        () -> service.recover(retired.idempotencyKey(), retired.releaseKey(), null))
                .hasMessageContaining("410 GONE");
        assertThat(service.recover(retired.idempotencyKey(), UUID.randomUUID(), null)).isEmpty();
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void recoveryAndDuplicateReleasesObserveTheCommittedOrderState() throws Exception {
        var tx = new TransactionTemplate(transactionManager);
        UUID attempt = UUID.randomUUID();
        UUID release = UUID.randomUUID();
        String name = "DL-LOCK-" + attempt;
        String branchCode = name.substring(0, 16);
        var now = LocalDateTime.now(ZoneId.of("Asia/Kolkata"));
        Long orderId =
                jdbc.queryForObject(
                        """
WITH branch AS (
    INSERT INTO branches(code,name) VALUES (?,'Delivery lock test') RETURNING id
), zone AS (
    INSERT INTO delivery_zones(branch_id,locality_key,postal_code,opens_at,closes_at,active,rider_paused)
    SELECT id,'hazratganj','226001','10:00','20:00',true,false FROM branch RETURNING id
), delivery_window AS (
    INSERT INTO delivery_capacity_windows(zone_id,service_date,starts_at,ends_at,rider_capacity,reserved_count,paused)
    SELECT id,?,'11:00','12:00',1,1,false FROM zone RETURNING id
), hold AS (
    INSERT INTO delivery_rider_holds(hold_key,window_id,request_fingerprint,expires_at)
    SELECT ?,id,repeat('0',64),now() + interval '10 minutes' FROM delivery_window RETURNING hold_key,window_id
), delivery AS (
    INSERT INTO orders(order_number,branch_id,customer_name,customer_phone,total_amount,order_status,
                       reservation_expires_at,fulfillment_type,delivery_window_id,delivery_hold_key,
                       delivery_address_line,delivery_locality,delivery_postal_code,delivery_release_key_hash)
    SELECT ?,branch.id,'Test customer','9999999999',100,'PENDING_PAYMENT',?,'DELIVERY',hold.window_id,
           hold.hold_key,'Test address','Hazratganj','226001',? FROM branch,hold RETURNING id
)
INSERT INTO order_idempotency(idempotency_key,request_hash,order_id)
SELECT ?,repeat('0',64),id FROM delivery RETURNING order_id
""",
                        Long.class,
                        branchCode,
                        now.toLocalDate().plusDays(1),
                        name,
                        name,
                        now.plusMinutes(5),
                        DeliveryOrderCreationService.digest(release.toString()),
                        attempt.toString());
        try {
            var recovered =
                    whileOrderLocked(
                            tx,
                            () -> {
                                paymentService.createPendingPayment(
                                        name, PaymentProviderType.RAZORPAY);
                                jdbc.update(
                                        "UPDATE orders SET reservation_expires_at=? WHERE id=?",
                                        now.minusMinutes(1),
                                        orderId);
                            },
                            () -> deliveryOrders.recover(attempt, release, null).orElseThrow());
            assertThat(recovered.reservationExpired()).isTrue();
            assertThat(recovered.paymentStatus()).isEqualTo(PaymentStatus.PENDING);
            assertThat(reservationExpiry.abandonDeliveryReservation(name, release)).isFalse();

            tx.executeWithoutResult(
                    status -> {
                        jdbc.update(
                                "UPDATE orders SET reservation_expires_at=? WHERE id=?",
                                now.plusMinutes(5),
                                orderId);
                        jdbc.update("DELETE FROM payments WHERE order_id=?", orderId);
                    });
            boolean duplicate =
                    whileOrderLocked(
                            tx,
                            () ->
                                    assertThat(
                                                    reservationExpiry.abandonDeliveryReservation(
                                                            name, release))
                                            .isTrue(),
                            () -> reservationExpiry.abandonDeliveryReservation(name, release));
            assertThat(duplicate).isFalse();
            assertThat(deliveryOrders.recover(attempt, release, null))
                    .hasValueSatisfying(
                            result ->
                                    assertThat(result.orderStatus())
                                            .isEqualTo(OrderStatus.CANCELLED));
            assertThat(
                            jdbc.queryForObject(
                                    """
SELECT w.reserved_count FROM delivery_capacity_windows w
JOIN delivery_rider_holds h ON h.window_id=w.id WHERE h.hold_key=?
""",
                                    Integer.class,
                                    name))
                    .isZero();
        } finally {
            tx.executeWithoutResult(
                    status -> {
                        jdbc.update("DELETE FROM payments WHERE order_id=?", orderId);
                        jdbc.update("DELETE FROM order_idempotency WHERE order_id=?", orderId);
                        jdbc.update("DELETE FROM orders WHERE id=?", orderId);
                        jdbc.update("DELETE FROM delivery_rider_holds WHERE hold_key=?", name);
                        jdbc.update(
                                "DELETE FROM delivery_capacity_windows WHERE zone_id IN (SELECT"
                                        + " z.id FROM delivery_zones z JOIN branches b ON"
                                        + " b.id=z.branch_id WHERE b.code=?)",
                                branchCode);
                        jdbc.update(
                                "DELETE FROM delivery_zones WHERE branch_id IN (SELECT id FROM"
                                        + " branches WHERE code=?)",
                                branchCode);
                        jdbc.update("DELETE FROM branches WHERE code=?", branchCode);
                    });
        }
    }

    private <T> T whileOrderLocked(TransactionTemplate tx, Runnable first, Supplier<T> second)
            throws Exception {
        var worker = Executors.newSingleThreadExecutor();
        var workerPid = new CompletableFuture<Integer>();
        var result = new CompletableFuture<T>();
        try {
            tx.executeWithoutResult(
                    status -> {
                        first.run();
                        worker.submit(
                                () -> {
                                    try {
                                        result.complete(
                                                tx.execute(
                                                        workerStatus -> {
                                                            workerPid.complete(
                                                                    jdbc.queryForObject(
                                                                            "SELECT"
                                                                                + " pg_backend_pid()",
                                                                            Integer.class));
                                                            return second.get();
                                                        }));
                                    } catch (RuntimeException failure) {
                                        workerPid.completeExceptionally(failure);
                                        result.completeExceptionally(failure);
                                    }
                                });
                        int pid = workerPid.orTimeout(5, TimeUnit.SECONDS).join();
                        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                        boolean blocked = false;
                        while (!result.isDone() && System.nanoTime() < deadline && !blocked) {
                            blocked =
                                    Boolean.TRUE.equals(
                                            jdbc.queryForObject(
                                                    "SELECT"
                                                        + " pg_backend_pid()=ANY(pg_blocking_pids(?))",
                                                    Boolean.class,
                                                    pid));
                            if (!blocked)
                                java.util.concurrent.locks.LockSupport.parkNanos(
                                        TimeUnit.MILLISECONDS.toNanos(20));
                        }
                        assertThat(blocked)
                                .as("the other transaction waits for the order row lock")
                                .isTrue();
                    });
            return result.get(5, TimeUnit.SECONDS);
        } finally {
            worker.shutdownNow();
        }
    }
}
