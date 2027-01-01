package com.gokulsweets.restaurant.order.correction;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.gokulsweets.restaurant.branch.BranchRepository;
import com.gokulsweets.restaurant.customer.identity.CustomerVisitPolicy;
import com.gokulsweets.restaurant.customer.notification.CustomerNotificationInbox;
import com.gokulsweets.restaurant.order.acceptance.OrderAcceptance;
import com.gokulsweets.restaurant.payment.service.PaymentStatusService;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.PermissionName;

import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

@SpringBootTest(
        properties = {
            "spring.datasource.hikari.maximum-pool-size=3",
            "spring.datasource.hikari.minimum-idle=0",
            "payment.refund-check-interval-ms=3600000",
            "gokul.order-acceptance.enabled=true",
            "gokul.environment-isolation.environment=DEV",
            "gokul.order-acceptance.poll-ms=3600000"
        })
@org.springframework.test.annotation.DirtiesContext(
        classMode = org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
class OrderCorrectionIntegrationTest {
    @Autowired
    com.gokulsweets.restaurant.inventory.service.OrderInventoryLifecycleService inventory;

    @Autowired JdbcTemplate jdbc;
    @Autowired OrderCorrectionService corrections;
    @Autowired OrderAcceptance acceptance;
    @Autowired com.gokulsweets.restaurant.order.service.OrderQueryService customerOrders;
    @Autowired BranchRepository branches;
    @Autowired com.gokulsweets.restaurant.order.repository.OrderRepository orders;
    @Autowired com.gokulsweets.restaurant.staff.notification.StaffOrderAlerts staffAlerts;
    @Autowired CustomerVisitPolicy visits;
    @Autowired com.gokulsweets.restaurant.rebate.RebateVisitRuleController visitRules;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactions;
    @MockitoBean StaffAuthorizationService staff;
    @MockitoSpyBean CustomerNotificationInbox customerNotifications;
    @Autowired PaymentStatusService paymentStatus;

    @TestBean(name = "inventoryClock", methodName = "testClock")
    Clock clock;

    @TestBean(name = "pickupSlotValidationService", methodName = "testPickupValidation")
    com.gokulsweets.restaurant.pickup.PickupSlotValidationService pickupValidation;

    static com.gokulsweets.restaurant.pickup.PickupSlotValidationService testPickupValidation() {
        // Pickup validation owns its clock independently of inventoryClock.
        return new com.gokulsweets.restaurant.pickup.PickupSlotValidationService(
                Clock.fixed(NOW, ZoneId.of("Asia/Kolkata")));
    }

    long staffId;
    long source,
            target,
            sourceSlot,
            targetSlot,
            product,
            order,
            payment,
            sourceBp,
            targetBp,
            sourceStock,
            targetStock;
    String reference;
    UUID subject;
    static final Instant NOW = Instant.parse("2026-10-05T04:00:00Z");

    static Clock testClock() {
        return new AdjustableClock(NOW);
    }

    // A real clock avoids inline-spy races when correction tests use concurrent transactions.
    static final class AdjustableClock extends Clock {
        private volatile Instant current;

        AdjustableClock(Instant current) {
            this.current = current;
        }

        void setInstant(Instant current) {
            this.current = current;
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("Asia/Kolkata");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(current, zone);
        }

        @Override
        public Instant instant() {
            return current;
        }
    }

    @BeforeEach
    void setup() {
        ((AdjustableClock) clock).setInstant(NOW);
        var user = new com.gokulsweets.restaurant.staff.StaffUser();
        user.setId(
                jdbc.queryForObject(
                        "INSERT INTO staff_users(username,password_hash,full_name,role_id) VALUES"
                                + " (?,'test-only','Correction manager',(SELECT id FROM roles WHERE"
                                + " name='MANAGER')) RETURNING id",
                        Long.class,
                        "correction-" + UUID.randomUUID()));
        var role = new com.gokulsweets.restaurant.staff.Role();
        role.setName("MANAGER");
        user.setRole(role);
        when(staff.getCurrentStaff()).thenReturn(user);
        staffId = user.getId();
        reference = ("FIX-" + UUID.randomUUID()).toUpperCase(Locale.ROOT);
        subject = UUID.randomUUID();
        source = branch(reference + "S");
        target = branch(reference + "T");
        sourceSlot = slot(source, 1);
        targetSlot = slot(target, 0);
        long category =
                jdbc.queryForObject(
                        "INSERT INTO categories(code,name) VALUES (?,'Correction') RETURNING id",
                        Long.class,
                        reference);
        long tax =
                jdbc.queryForObject(
                        "INSERT INTO tax_categories(code,name,cgst_rate,sgst_rate) VALUES"
                                + " (?,'Correction tax',0,0) RETURNING id",
                        Long.class,
                        reference);
        product =
                jdbc.queryForObject(
                        "INSERT INTO"
                            + " products(code,name,category_id,tax_category_id,sale_mode,base_price)"
                            + " VALUES (?,'Correction item',?,?,'UNIT',100) RETURNING id",
                        Long.class,
                        reference,
                        category,
                        tax);
        sourceBp = bp(source);
        targetBp = bp(target);
        sourceStock = stock(sourceBp, 1);
        targetStock = stock(targetBp, 0);
        order =
                jdbc.queryForObject(
                        "INSERT INTO"
                            + " orders(order_number,branch_id,pickup_slot_id,customer_name,customer_phone,customer_phone_normalized,pickup_type,order_status,reservation_expires_at,subtotal,total_amount)"
                            + " VALUES"
                            + " (?,?,?,'Customer','9876543210','9876543210','NORMAL','CONFIRMED',TIMESTAMP"
                            + " '2026-10-05 09:45:00',100,100) RETURNING id",
                        Long.class,
                        reference,
                        source,
                        sourceSlot);
        jdbc.update(
                "INSERT INTO"
                    + " order_items(order_id,product_id,product_name,sale_mode,quantity,unit_price,tax_rate,tax_amount,line_total)"
                    + " VALUES (?,?,'Correction item','UNIT',1,100,0,0,100)",
                order,
                product);
        payment =
                jdbc.queryForObject(
                        "INSERT INTO"
                            + " payments(order_id,provider,amount,payment_status,paid_at,provider_order_id,provider_payment_id)"
                            + " VALUES (?,'RAZORPAY',100,'PAID',TIMESTAMP '2026-10-05"
                            + " 09:25:00',?,?) RETURNING id",
                        Long.class,
                        order,
                        reference + "-provider",
                        reference + "-payment");
        jdbc.update(
                "INSERT INTO"
                    + " inventory_reservations(allocation_id,reservation_key,order_number,quantity,status,confirmed_at,created_at,updated_at)"
                    + " VALUES"
                    + " (?,?,?,1,'CONFIRMED',CURRENT_TIMESTAMP,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                sourceStock,
                reference + "-original",
                reference);
        jdbc.update(
                "INSERT INTO verified_order_ownership(order_id,environment,verified_subject_id)"
                        + " VALUES (?,'DEV',?)",
                order,
                subject);
        jdbc.update("INSERT INTO order_pickup_codes(order_id,code) VALUES (?,'0042')", order);
    }

    long branch(String code) {
        return jdbc.queryForObject(
                "INSERT INTO branches(code,name) VALUES (?,'Correction branch') RETURNING id",
                Long.class,
                code);
    }

    long slot(long branch, int booked) {
        return jdbc.queryForObject(
                "INSERT INTO"
                    + " pickup_slots(branch_id,slot_date,start_time,end_time,capacity,booked_count)"
                    + " VALUES (?,DATE '2026-10-05','18:00','19:00',20,?) RETURNING id",
                Long.class,
                branch,
                booked);
    }

    long bp(long branch) {
        long id =
                jdbc.queryForObject(
                        "INSERT INTO branch_products(branch_id,product_id) VALUES (?,?) RETURNING"
                                + " id",
                        Long.class,
                        branch,
                        product);
        jdbc.update(
                "INSERT INTO"
                    + " branch_inventory_policies(branch_product_id,control_mode,inventory_unit,online_enabled,created_at,updated_at)"
                    + " VALUES (?,'READY_STOCK','PIECE',true,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)",
                id);
        return id;
    }

    long stock(long bp, int committed) {
        return jdbc.queryForObject(
                "INSERT INTO"
                    + " inventory_daily_allocations(branch_product_id,service_date,status,inventory_unit,approved_quantity,ready_quantity,committed_quantity,created_at,updated_at)"
                    + " VALUES (?,DATE"
                    + " '2026-10-05','READY','PIECE',10,10,?,CURRENT_TIMESTAMP,CURRENT_TIMESTAMP)"
                    + " RETURNING id",
                Long.class,
                bp,
                committed);
    }

    @Test
    void readyDeliveryCannotCancelUntilItsPartnerBookingIsReleased() {
        jdbc.update(
                """
WITH zone AS (
    INSERT INTO delivery_zones(branch_id,locality_key,postal_code,opens_at,closes_at,active,rider_paused)
    VALUES (?,'hazratganj','226001','10:00','20:00',true,false) RETURNING id
), window_row AS (
    INSERT INTO delivery_capacity_windows(zone_id,service_date,starts_at,ends_at,rider_capacity,paused)
    SELECT id,current_date,'11:00','12:00',1,false FROM zone RETURNING id
), hold AS (
    INSERT INTO delivery_rider_holds(hold_key,window_id,request_fingerprint,expires_at)
    SELECT ?,id,repeat('0',64),clock_timestamp()+interval '10 minutes' FROM window_row
    RETURNING hold_key,window_id
)
UPDATE orders SET fulfillment_type='DELIVERY',order_status='READY_FOR_DELIVERY',
    pickup_slot_id=NULL,pickup_type=NULL,priority_charge=0,admin_override=false,
    delivery_window_id=hold.window_id,delivery_hold_key=hold.hold_key,
    delivery_address_line='Test address',delivery_locality='Hazratganj',delivery_postal_code='226001'
FROM hold WHERE orders.id=?
""",
                source,
                "delivery-" + UUID.randomUUID(),
                order);
        jdbc.update(
                """
INSERT INTO delivery_partner_fallback(order_id,booking_key,reference,state,updated_by)
VALUES (?,? ,?,'CONFIRMED',?)
""",
                order,
                UUID.randomUUID(),
                "Courier-" + reference,
                staffId);
        var preview = corrections.preview(reference, true);
        assertThat(preview.canCancel()).isFalse();
        assertThatThrownBy(
                        () ->
                                corrections.cancel(
                                        reference,
                                        new OrderCorrectionService.Cancellation(
                                                UUID.randomUUID(),
                                                "Customer requested cancellation",
                                                preview.refundAmount(),
                                                preview.retainedCharges()),
                                        true))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("courier release");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT order_status FROM orders WHERE id=?", String.class, order))
                .isEqualTo("READY_FOR_DELIVERY");
        jdbc.update(
                "UPDATE delivery_partner_fallback SET state='RELEASED' WHERE order_id=?", order);
        assertThat(corrections.preview(reference, true).canCancel()).isTrue();
    }

    OrderCorrectionService.Cancellation cancel(UUID key) {
        var preview = corrections.preview(reference, false);
        return new OrderCorrectionService.Cancellation(
                key, "Wrong branch", preview.refundAmount(), preview.retainedCharges());
    }

    int booked(long slot) {
        return jdbc.queryForObject(
                "SELECT booked_count FROM pickup_slots WHERE id=?", Integer.class, slot);
    }

    long branchOf() {
        return jdbc.queryForObject("SELECT branch_id FROM orders WHERE id=?", Long.class, order);
    }

    @Test
    void customerRequestedPickupTimingChangePreservesPaymentAndIsIdempotent() {
        long next =
                jdbc.queryForObject(
                        "INSERT INTO"
                            + " pickup_slots(branch_id,slot_date,start_time,end_time,capacity,booked_count)"
                            + " VALUES (?,DATE '2026-10-05','16:00','16:30',20,0) RETURNING id",
                        Long.class,
                        source);
        var input =
                new OrderCorrectionService.Reschedule(
                        UUID.randomUUID(), next, "Customer asked for a later pickup");
        corrections.reschedule(reference, input);
        corrections.reschedule(reference, input);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT pickup_slot_id FROM orders WHERE id=?", Long.class, order))
                .isEqualTo(next);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM order_corrections WHERE order_id=? AND"
                                        + " kind='RESCHEDULE'",
                                Integer.class,
                                order))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT payment_status FROM payments WHERE id=?",
                                String.class,
                                payment))
                .isEqualTo("PAID");
        jdbc.update("UPDATE orders SET order_status='PREPARING' WHERE id=?", order);
        assertThatThrownBy(
                        () ->
                                corrections.reschedule(
                                        reference,
                                        new OrderCorrectionService.Reschedule(
                                                UUID.randomUUID(), sourceSlot, "Customer asked")))
                .hasMessageContaining("before preparation");
    }

    @Test
    void futureSlotCancellationEndsExactlyAtPreparationEligibility() {
        var deadline = corrections.preview(reference, false).cancellationDeadline();
        assertThat(deadline).isAfter(NOW.plusSeconds(600));
        ((AdjustableClock) clock).setInstant(deadline.minusSeconds(120));
        var preview = corrections.preview(reference, false);
        assertThat(preview.canCancel()).isTrue();
        assertThat(
                        Duration.between(preview.serverTime(), preview.cancellationDeadline())
                                .toSeconds())
                .isEqualTo(120);
        var input = cancel(UUID.randomUUID());
        ((AdjustableClock) clock).setInstant(deadline.minusSeconds(1));
        assertThat(corrections.preview(reference, false).canCancel()).isTrue();
        ((AdjustableClock) clock).setInstant(deadline);
        assertThat(corrections.preview(reference, false).canCancel()).isFalse();
        assertThatThrownBy(() -> corrections.cancel(reference, input, false))
                .hasMessageContaining("window");
        assertThat(booked(sourceSlot)).isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT payment_status FROM payments WHERE id=?",
                                String.class,
                                payment))
                .isEqualTo("PAID");
    }

    @Test
    void currentSlotAndStartedPreparationCannotBeCancelledByCustomer() {
        ((AdjustableClock) clock).setInstant(Instant.parse("2026-10-05T12:30:00Z")); // 18:00 IST
        jdbc.update(
                "UPDATE payments SET paid_at=TIMESTAMP '2026-10-05 18:00:00' WHERE id=?", payment);
        assertThat(corrections.preview(reference, false).canCancel()).isFalse();
        assertThatThrownBy(() -> corrections.cancel(reference, cancel(UUID.randomUUID()), false))
                .hasMessageContaining("window");
        ((AdjustableClock) clock).setInstant(NOW);
        jdbc.update("UPDATE orders SET order_status='PREPARING' WHERE id=?", order);
        assertThat(corrections.preview(reference, false).canCancel()).isFalse();
        assertThat(corrections.preview(reference, true).canCancel()).isTrue();
        assertThat(booked(sourceSlot)).isEqualTo(1);
    }

    @Test
    void cancellationUsesPriorityAndEarlyPreparationPolicies() {
        var normal = corrections.preview(reference, false).cancellationDeadline();
        jdbc.update("UPDATE orders SET pickup_type='PRIORITY' WHERE id=?", order);
        assertThat(corrections.preview(reference, false).cancellationDeadline())
                .isEqualTo(normal.plusSeconds(1800));
        jdbc.update(
                "UPDATE branch_products SET early_preparation_allowed=true WHERE id=?", sourceBp);
        assertThat(corrections.preview(reference, false).canCancel()).isFalse();
    }

    @Test
    void refundDetailsExposeProviderAndMerchantReferencesWithoutInventingAnId() {
        var pending = corrections.cancel(reference, cancel(UUID.randomUUID()), false);
        assertThat(pending.refundReferenceId()).startsWith("GKC-");
        assertThat(pending.providerRefundId()).isNull();
        assertThat(pending.refundProvider()).isEqualTo("RAZORPAY");
        jdbc.update(
                "UPDATE payments SET"
                    + " payment_status='REFUNDED',provider_refund_id='refund_provider_123' WHERE"
                    + " id=?",
                payment);
        var confirmed = corrections.preview(reference, false);
        assertThat(confirmed.providerRefundId()).isEqualTo("refund_provider_123");
        assertThat(confirmed.refundReferenceId()).isEqualTo(pending.refundReferenceId());
        assertThat(confirmed.refundStatus()).isEqualTo("REFUNDED");
    }

    @Test
    void automaticFullRefundShowsActualRefundRatherThanFoodCancellationQuote() {
        jdbc.update(
                "UPDATE orders SET order_status='CANCELLED',convenience_fee=10,total_amount=110"
                        + " WHERE id=?",
                order);
        jdbc.update(
                "UPDATE payments SET"
                    + " amount=110,payment_status='REFUNDED',refund_reference_id='auto-refund',provider_refund_id='provider-auto'"
                    + " WHERE id=?",
                payment);
        var summary = corrections.preview(reference, false);
        assertThat(summary.refundAmount()).isEqualByComparingTo("110");
        assertThat(summary.retainedCharges()).isEqualByComparingTo("0");
        assertThat(summary.providerRefundId()).isEqualTo("provider-auto");
    }

    @Test
    void foodRefundExcludesInclusiveFeesAndRepeatedRequestReleasesExactlyOnce() {
        jdbc.update(
                "UPDATE orders SET"
                    + " convenience_fee=10,convenience_fee_tax=1,payment_fee=2,payment_fee_tax=.20,priority_charge=5,total_amount=117"
                    + " WHERE id=?",
                order);
        jdbc.update("UPDATE payments SET amount=117 WHERE id=?", payment);
        var input = cancel(UUID.randomUUID());
        assertThat(input.acceptedRefundAmount()).isEqualByComparingTo("100");
        assertThat(input.acceptedRetainedCharges()).isEqualByComparingTo("17");
        var result = corrections.cancel(reference, input, false);
        assertThat(result.refundStatus()).isEqualTo("REFUND_PENDING");
        corrections.cancel(reference, input, false);
        assertThat(booked(sourceSlot)).isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT amount FROM payments WHERE id=?",
                                BigDecimal.class,
                                payment))
                .isEqualByComparingTo("117");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT refund_amount FROM payments WHERE id=?",
                                BigDecimal.class,
                                payment))
                .isEqualByComparingTo("100");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT committed_quantity FROM inventory_daily_allocations WHERE"
                                        + " id=?",
                                BigDecimal.class,
                                sourceStock))
                .isZero();
        assertThatThrownBy(
                        () ->
                                corrections.cancel(
                                        reference,
                                        new OrderCorrectionService.Cancellation(
                                                input.requestKey(),
                                                input.reason(),
                                                BigDecimal.ONE,
                                                input.acceptedRetainedCharges()),
                                        false))
                .hasMessageContaining("request key");
    }

    @Test
    void refundReferencesAreUniqueAcrossOrdersAndStableOnRetry() {
        var key = UUID.randomUUID();
        var input = cancel(key);
        corrections.cancel(reference, input, false);
        String first =
                jdbc.queryForObject(
                        "SELECT refund_reference_id FROM payments WHERE id=?",
                        String.class,
                        payment);
        assertThat(UUID.fromString(first.substring(4))).isNotNull();
        corrections.cancel(reference, input, false);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT refund_reference_id FROM payments WHERE id=?",
                                String.class,
                                payment))
                .isEqualTo(first);
        // Request keys are scoped to an order and cannot be used as the provider's global refund
        // id.
        setup();
        corrections.cancel(reference, cancel(key), false);
        String second =
                jdbc.queryForObject(
                        "SELECT refund_reference_id FROM payments WHERE id=?",
                        String.class,
                        payment);
        assertThat(UUID.fromString(second.substring(4))).isNotNull();
        assertThat(second).isNotEqualTo(first);
    }

    @Test
    void staleRefundReviewAndCollectedOrderCannotCancel() {
        var stale = cancel(UUID.randomUUID());
        jdbc.update("UPDATE orders SET convenience_fee=5 WHERE id=?", order);
        assertThatThrownBy(() -> corrections.cancel(reference, stale, false))
                .hasMessageContaining("Review");
        jdbc.update("UPDATE orders SET order_status='PICKED_UP' WHERE id=?", order);
        assertThat(corrections.preview(reference, true).canCancel()).isFalse();
    }

    @Test
    void transferMovesStockCapacityAndRetainsPublicNumberAndPickupCode() {
        Long number =
                jdbc.queryForObject(
                        "SELECT customer_order_number FROM orders WHERE id=?", Long.class, order);
        var input =
                new OrderCorrectionService.Transfer(
                        UUID.randomUUID(), target, targetSlot, "Wrong branch");
        corrections.transfer(reference, input);
        corrections.transfer(reference, input);
        assertThat(branchOf()).isEqualTo(target);
        assertThat(booked(sourceSlot)).isZero();
        assertThat(booked(targetSlot)).isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT committed_quantity FROM inventory_daily_allocations WHERE"
                                        + " id=?",
                                BigDecimal.class,
                                sourceStock))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT committed_quantity FROM inventory_daily_allocations WHERE"
                                        + " id=?",
                                BigDecimal.class,
                                targetStock))
                .isEqualByComparingTo("1");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT customer_order_number FROM orders WHERE id=?",
                                Long.class,
                                order))
                .isEqualTo(number);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT code FROM order_pickup_codes WHERE order_id=?",
                                String.class,
                                order))
                .isEqualTo("0042");
        inventory.fulfilOrderInventory(reference, "test staff");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT fulfilled_quantity FROM inventory_daily_allocations WHERE"
                                        + " id=?",
                                BigDecimal.class,
                                targetStock))
                .isEqualByComparingTo("1");
    }

    @Test
    void transferRejectsDifferentRatesEvenWhenTaxAmountsRoundIdentically() {
        boolean taxEnabled =
                Boolean.TRUE.equals(
                        jdbc.queryForObject(
                                "SELECT enabled FROM tax_collection_settings WHERE id=1",
                                Boolean.class));
        jdbc.update("UPDATE tax_collection_settings SET enabled=true WHERE id=1");
        try {
            jdbc.update("UPDATE branch_products SET price_override=0.01 WHERE id=?", targetBp);
            jdbc.update(
                    "UPDATE order_items SET unit_price=0.01,line_total=0.01,tax_rate=0,tax_amount=0"
                            + " WHERE order_id=?",
                    order);
            jdbc.update("UPDATE orders SET subtotal=0.01,total_amount=0.01 WHERE id=?", order);
            jdbc.update(
                    "UPDATE tax_categories SET cgst_rate=2.5,sgst_rate=2.5 WHERE id=(SELECT"
                            + " tax_category_id FROM products WHERE id=?)",
                    product);
            assertThatThrownBy(
                            () ->
                                    corrections.transfer(
                                            reference,
                                            new OrderCorrectionService.Transfer(
                                                    UUID.randomUUID(),
                                                    target,
                                                    targetSlot,
                                                    "Wrong branch")))
                    .hasMessageContaining("taxes differ");
            assertThat(branchOf()).isEqualTo(source);
            assertThat(booked(sourceSlot)).isEqualTo(1);
            assertThat(booked(targetSlot)).isZero();
            assertThat(
                            jdbc.queryForObject(
                                    "SELECT COUNT(*) FROM order_corrections WHERE order_id=?",
                                    Long.class,
                                    order))
                    .isZero();
        } finally {
            jdbc.update("UPDATE tax_collection_settings SET enabled=? WHERE id=1", taxEnabled);
        }
    }

    @Test
    void differingPriceOrUnavailableStockRollsBackSource() {
        jdbc.update("UPDATE branch_products SET price_override=110 WHERE id=?", targetBp);
        assertThatThrownBy(
                        () ->
                                corrections.transfer(
                                        reference,
                                        new OrderCorrectionService.Transfer(
                                                UUID.randomUUID(),
                                                target,
                                                targetSlot,
                                                "Wrong branch")))
                .hasMessageContaining("prices");
        jdbc.update("UPDATE branch_products SET price_override=NULL WHERE id=?", targetBp);
        jdbc.update(
                "UPDATE inventory_daily_allocations SET approved_quantity=0,ready_quantity=0 WHERE"
                        + " id=?",
                targetStock);
        assertThatThrownBy(
                        () ->
                                corrections.transfer(
                                        reference,
                                        new OrderCorrectionService.Transfer(
                                                UUID.randomUUID(),
                                                target,
                                                targetSlot,
                                                "Wrong branch")))
                .isInstanceOf(RuntimeException.class);
        assertThat(branchOf()).isEqualTo(source);
        assertThat(booked(sourceSlot)).isEqualTo(1);
        assertThat(booked(targetSlot)).isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT committed_quantity FROM inventory_daily_allocations WHERE"
                                        + " id=?",
                                BigDecimal.class,
                                sourceStock))
                .isEqualByComparingTo("1");
    }

    @Test
    void receivingBranchAuthorizationAndPreparationAreChecked() {
        doThrow(
                        new org.springframework.security.access.AccessDeniedException(
                                "Receiving branch denied"))
                .when(staff)
                .requireBranchAccess(target);
        assertThatThrownBy(
                        () ->
                                corrections.transfer(
                                        reference,
                                        new OrderCorrectionService.Transfer(
                                                UUID.randomUUID(),
                                                target,
                                                targetSlot,
                                                "Wrong branch")))
                .hasMessageContaining("denied");
        reset(staff);
        jdbc.update("UPDATE orders SET order_status='PREPARING' WHERE id=?", order);
        assertThatThrownBy(
                        () ->
                                corrections.transfer(
                                        reference,
                                        new OrderCorrectionService.Transfer(
                                                UUID.randomUUID(),
                                                target,
                                                targetSlot,
                                                "Wrong branch")))
                .hasMessageContaining("before preparation");
    }

    @Test
    void simultaneousCancellationOnlyRequestsOneRefund() throws Exception {
        var input = cancel(UUID.randomUUID());
        try (var executor = Executors.newFixedThreadPool(2)) {
            var start = new CountDownLatch(1);
            var first =
                    executor.submit(
                            () -> {
                                start.await();
                                return corrections.cancel(reference, input, false);
                            });
            var second =
                    executor.submit(
                            () -> {
                                start.await();
                                return corrections.cancel(reference, input, false);
                            });
            start.countDown();
            assertThat(first.get(15, TimeUnit.SECONDS).refundStatus()).isEqualTo("REFUND_PENDING");
            assertThat(second.get(15, TimeUnit.SECONDS).refundStatus()).isEqualTo("REFUND_PENDING");
        }
        assertThat(booked(sourceSlot)).isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT COUNT(*) FROM order_corrections WHERE order_id=? AND"
                                        + " kind='CANCEL'",
                                Integer.class,
                                order))
                .isEqualTo(1);
    }

    long rebate() {
        // Offer previews use the business wall clock, independently of inventoryClock.
        // Keep this concurrency fixture active regardless of the day CI runs.
        var now = LocalDateTime.now(ZoneId.of("Asia/Kolkata"));
        return jdbc.queryForObject(
                "INSERT INTO"
                    + " rebates(code,name,scope,rebate_type,rebate_value,branch_id,valid_from,valid_until,created_by)"
                    + " VALUES (?,'Visit offer','GENERAL','FIXED_AMOUNT',5,?,?,?,?) RETURNING id",
                Long.class,
                reference,
                source,
                java.sql.Timestamp.valueOf(now.minusDays(1)),
                java.sql.Timestamp.valueOf(now.plusDays(1)),
                staff.getCurrentStaff().getId());
    }

    @Test
    void visitOfferRequiresCompletedOwnerAndDefaultsRemainOpen() {
        long rebate = rebate();
        var draft = new com.gokulsweets.restaurant.order.entity.Order();
        draft.setVerifiedOfferSubject(
                new com.gokulsweets.restaurant.customer.identity.VerifiedOrderOwnership.Subject(
                        "DEV", subject));
        assertThat(visits.offerEligible(rebate, draft)).isTrue();
        visitRules.save(
                rebate,
                new com.gokulsweets.restaurant.rebate.RebateVisitRuleController.Input(
                        1, "First visit"));
        assertThat(visits.offerEligible(rebate, draft)).isFalse();
        jdbc.update("UPDATE orders SET order_status='PICKED_UP' WHERE id=?", order);
        assertThat(visits.offerEligible(rebate, draft)).isTrue();
        assertThat(
                        visits.offerEligible(
                                rebate, new com.gokulsweets.restaurant.order.entity.Order()))
                .isFalse();
        draft.setVerifiedOfferSubject(
                new com.gokulsweets.restaurant.customer.identity.VerifiedOrderOwnership.Subject(
                        "PROD", subject));
        assertThat(visits.offerEligible(rebate, draft)).isFalse();
    }

    @Test
    void acceptedEligibilityLocksConcurrentPolicyCreationButReadOnlyPreviewDoesNot()
            throws Exception {
        long rebate = rebate();
        var draft = new com.gokulsweets.restaurant.order.entity.Order();
        var read = new org.springframework.transaction.support.TransactionTemplate(transactions);
        read.setReadOnly(true);
        Boolean preview =
                read.execute(
                        tx -> {
                            jdbc.execute("SET TRANSACTION READ ONLY");
                            return visits.offerEligible(rebate, draft);
                        });
        assertThat(preview).isTrue();
        var locked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var accepting =
                    executor.submit(
                            () ->
                                    new org.springframework.transaction.support.TransactionTemplate(
                                                    transactions)
                                            .execute(
                                                    tx -> {
                                                        assertThat(
                                                                        visits.offerEligible(
                                                                                rebate,
                                                                                draft,
                                                                                CustomerVisitPolicy
                                                                                        .SelectionMode
                                                                                        .ACCEPTANCE))
                                                                .isTrue();
                                                        locked.countDown();
                                                        try {
                                                            if (!release.await(5, TimeUnit.SECONDS))
                                                                throw new IllegalStateException(
                                                                        "Policy test timeout");
                                                        } catch (InterruptedException e) {
                                                            Thread.currentThread().interrupt();
                                                            throw new RuntimeException(e);
                                                        }
                                                        return true;
                                                    }));
            assertThat(locked.await(5, TimeUnit.SECONDS)).isTrue();
            var update =
                    executor.submit(
                            () -> {
                                started.countDown();
                                visitRules.save(
                                        rebate,
                                        new com.gokulsweets.restaurant.rebate
                                                .RebateVisitRuleController.Input(
                                                5, "Regular visit offer"));
                                return true;
                            });
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            try {
                assertThatThrownBy(() -> update.get(150, TimeUnit.MILLISECONDS))
                        .isInstanceOf(TimeoutException.class);
            } finally {
                release.countDown();
            }
            assertThat(accepting.get(5, TimeUnit.SECONDS)).isTrue();
            assertThat(update.get(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(visits.offerEligible(rebate, draft)).isFalse();
    }

    @Autowired com.gokulsweets.restaurant.rebate.RebateEligibilityService rebateEligibility;

    @Test
    void writableMobilePreviewDoesNotBlockAuditedRuleChanges() throws Exception {
        long rebate = rebate();
        var draft = new com.gokulsweets.restaurant.order.entity.Order();
        var branch = new com.gokulsweets.restaurant.branch.Branch();
        branch.setId(source);
        draft.setBranch(branch);
        draft.setSubtotal(new BigDecimal("100"));
        var previewed = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var preview =
                    executor.submit(
                            () ->
                                    new org.springframework.transaction.support.TransactionTemplate(
                                                    transactions)
                                            .execute(
                                                    tx -> {
                                                        assertThat(
                                                                        rebateEligibility
                                                                                .previewDraft(
                                                                                        draft))
                                                                .anyMatch(
                                                                        offer ->
                                                                                offer.rebateId()
                                                                                        == rebate);
                                                        previewed.countDown();
                                                        try {
                                                            if (!release.await(5, TimeUnit.SECONDS))
                                                                throw new IllegalStateException(
                                                                        "Preview timeout");
                                                        } catch (InterruptedException e) {
                                                            Thread.currentThread().interrupt();
                                                            throw new RuntimeException(e);
                                                        }
                                                        return true;
                                                    }));
            assertThat(previewed.await(5, TimeUnit.SECONDS)).isTrue();
            try {
                var update =
                        executor.submit(
                                () -> {
                                    visitRules.save(
                                            rebate,
                                            new com.gokulsweets.restaurant.rebate
                                                    .RebateVisitRuleController.Input(
                                                    5, "Visit policy change during preview"));
                                    return true;
                                });
                assertThat(update.get(3, TimeUnit.SECONDS)).isTrue();
            } finally {
                release.countDown();
            }
            assertThat(preview.get(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(visits.offerEligible(rebate, draft)).isFalse();
    }

    @Test
    void badgeOnlyCountsCompletedPaidOwnedVisits() {
        assertThat(visits.completed("DEV", subject)).isZero();
        jdbc.update("UPDATE orders SET order_status='PICKED_UP' WHERE id=?", order);
        assertThat(visits.completed("DEV", subject)).isEqualTo(1);
        assertThat(visits.completed("PROD", subject)).isZero();
        assertThat(visits.completed("DEV", UUID.randomUUID())).isZero();
        jdbc.update("UPDATE payments SET payment_status='REFUND_PENDING' WHERE id=?", payment);
        assertThat(visits.completed("DEV", subject)).isZero();
    }

    void configureAcceptance() {
        long backup =
                jdbc.queryForObject(
                        "INSERT INTO staff_users(username,password_hash,full_name,role_id) SELECT"
                                + " ?,'test-only','Backup',role_id FROM staff_users WHERE id=?"
                                + " RETURNING id",
                        Long.class,
                        "backup-" + UUID.randomUUID(),
                        staffId);
        long manager =
                jdbc.queryForObject(
                        "INSERT INTO staff_users(username,password_hash,full_name,role_id) SELECT"
                                + " ?,'test-only','Manager',role_id FROM staff_users WHERE id=?"
                                + " RETURNING id",
                        Long.class,
                        "manager-" + UUID.randomUUID(),
                        staffId);
        jdbc.update(
                "INSERT INTO staff_branch_access(staff_user_id,branch_id) VALUES (?,?),(?,?),(?,?)",
                staffId,
                source,
                backup,
                source,
                manager,
                source);
        acceptance.configure(
                source, new OrderAcceptance.Policy(true, 180, staffId, backup, manager));
    }

    void enrollAcceptance() {
        configureAcceptance();
        var transaction =
                new org.springframework.transaction.support.TransactionTemplate(transactions);
        transaction.executeWithoutResult(status -> acceptance.enroll(payment));
        transaction.executeWithoutResult(status -> acceptance.enroll(payment));
    }

    @Test
    void duplicateEnrollmentAndDecisionRetryPreserveOneRecordedStaffDecision() {
        assertThat(acceptance.allowsPreparation(order)).isTrue();
        assertThat(
                        customerOrders
                                .getCustomerOrderHistory(List.of(reference))
                                .getFirst()
                                .branchAcceptanceStatus())
                .isNull();
        enrollAcceptance();
        assertThat(
                        customerOrders
                                .getCustomerOrderHistory(List.of(reference))
                                .getFirst()
                                .branchAcceptanceStatus())
                .isEqualTo("PENDING");
        assertThat(acceptance.allowsPreparation(order)).isFalse();
        assertThat(acceptance.queue(target)).isEmpty();
        assertThat(acceptance.queue(source))
                .singleElement()
                .satisfies(
                        value -> {
                            assertThat(value.orderNumber()).isEqualTo(reference);
                            assertThat(value.state()).isEqualTo("PENDING");
                        });
        UUID key = UUID.randomUUID();
        var command = new OrderAcceptance.Command("ACCEPT", "");
        assertThat(acceptance.decide(reference, key, command).state()).isEqualTo("ACCEPTED");
        assertThat(
                        customerOrders
                                .getCustomerOrderHistory(List.of(reference))
                                .getFirst()
                                .branchAcceptanceStatus())
                .isEqualTo("ACCEPTED");
        assertThat(acceptance.decide(reference, key, command).handler())
                .isEqualTo("Correction manager");
        assertThatThrownBy(
                        () ->
                                acceptance.decide(
                                        reference,
                                        key,
                                        new OrderAcceptance.Command("DECLINE", "late")))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        assertThat(acceptance.allowsPreparation(order)).isTrue();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM paid_order_acceptance_decisions WHERE"
                                        + " order_id=?",
                                Long.class,
                                order))
                .isEqualTo(1);
    }

    @Test
    void verifiedPaymentWaitsForBranchAcceptanceInTheCustomerInbox() {
        doReturn(true).when(customerNotifications).enabled();
        configureAcceptance();
        jdbc.update(
                """
UPDATE orders SET order_status='PENDING_PAYMENT',
    reservation_expires_at=(clock_timestamp() AT TIME ZONE 'Asia/Kolkata') + interval '5 minutes'
WHERE id=?
""",
                order);
        jdbc.update(
                """
UPDATE payments SET payment_status='PENDING', paid_at=NULL, provider_payment_id=NULL,
    expires_at=(clock_timestamp() AT TIME ZONE 'Asia/Kolkata') + interval '5 minutes'
WHERE id=?
""",
                payment);

        paymentStatus.markPaid(payment, reference + "-captured");
        assertThat(acceptance.queue(source))
                .singleElement()
                .extracting(OrderAcceptance.Decision::state)
                .isEqualTo("PENDING");
        new org.springframework.transaction.support.TransactionTemplate(transactions)
                .executeWithoutResult(status -> customerNotifications.orderReady(order));
        assertThat(
                        jdbc.queryForList(
                                "SELECT title FROM customer_notification_events WHERE target_id=?"
                                        + " ORDER BY id",
                                String.class,
                                reference))
                .containsExactly("Payment received");
        acceptance.decide(reference, UUID.randomUUID(), new OrderAcceptance.Command("ACCEPT", ""));
        assertThat(
                        jdbc.queryForList(
                                "SELECT title FROM customer_notification_events WHERE target_id=?"
                                        + " ORDER BY id",
                                String.class,
                                reference))
                .containsExactly("Payment received", "Branch accepted your order");
    }

    @Test
    void acceptedTransferRecordsReceivingHandlerAndRemovesOriginalQueueEntry() {
        enrollAcceptance();
        var input =
                new OrderCorrectionService.Transfer(
                        UUID.randomUUID(), target, targetSlot, "Move branch");
        assertThatThrownBy(() -> corrections.transfer(reference, input))
                .hasMessageContaining("Resolve branch acceptance");
        acceptance.decide(reference, UUID.randomUUID(), new OrderAcceptance.Command("ACCEPT", ""));
        doThrow(new AccessDeniedException("Preparation permission required"))
                .when(staff)
                .requirePermission(PermissionName.ORDER_START_PREPARATION);
        assertThatThrownBy(() -> corrections.transfer(reference, input))
                .isInstanceOf(AccessDeniedException.class);
        assertThat(branchOf()).isEqualTo(source);

        long receiver =
                jdbc.queryForObject(
                        "INSERT INTO staff_users(username,password_hash,full_name,role_id) SELECT"
                            + " ?,'test-only','Receiving handler',role_id FROM staff_users WHERE"
                            + " id=? RETURNING id",
                        Long.class,
                        "receiver-" + UUID.randomUUID(),
                        staffId);
        var receivingStaff = staff.getCurrentStaff();
        receivingStaff.setId(receiver);
        doNothing().when(staff).requirePermission(PermissionName.ORDER_START_PREPARATION);
        corrections.transfer(reference, input);
        corrections.transfer(reference, input);

        assertThat(acceptance.queue(source)).isEmpty();
        assertThat(acceptance.queue(target))
                .singleElement()
                .satisfies(
                        decision -> {
                            assertThat(decision.state()).isEqualTo("ACCEPTED");
                            assertThat(decision.handler()).isEqualTo("Receiving handler");
                        });
        assertThat(
                        jdbc.queryForObject(
                                "SELECT actor_id FROM paid_order_acceptance_decisions WHERE"
                                        + " order_id=?",
                                Long.class,
                                order))
                .isEqualTo(staffId);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT actor FROM order_corrections WHERE order_id=? AND"
                                        + " kind='TRANSFER'",
                                String.class,
                                order))
                .isEqualTo("staff:" + receiver);
    }

    @Test
    void deadlinePausesBranchBeforeOneRefundAndRejectsLateAcceptance() {
        jdbc.update("UPDATE orders SET convenience_fee=5,total_amount=105 WHERE id=?", order);
        jdbc.update("UPDATE payments SET amount=105 WHERE id=?", payment);
        var ordinaryCancellation = cancel(UUID.randomUUID());
        assertThat(ordinaryCancellation.acceptedRetainedCharges()).isEqualByComparingTo("5");
        enrollAcceptance();
        jdbc.update(
                "UPDATE paid_order_acceptance SET deadline=clock_timestamp()-interval '1 second', "
                        + "next_action_at=clock_timestamp()-interval '1 second' WHERE order_id=?",
                order);
        acceptance.advance(reference);
        assertThat(branches.isOrderAcceptancePaused(source)).isTrue();
        assertThat(branches.isOrderAcceptancePaused(target)).isFalse();
        assertThat(
                        customerOrders
                                .getCustomerOrderHistory(List.of(reference))
                                .getFirst()
                                .branchAcceptanceStatus())
                .isEqualTo("TIMED_OUT");
        assertThat(
                        acceptance
                                .decide(
                                        reference,
                                        UUID.randomUUID(),
                                        new OrderAcceptance.Command("ACCEPT", ""))
                                .state())
                .isEqualTo("TIMED_OUT");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT payment_status FROM payments WHERE id=?",
                                String.class,
                                payment))
                .isEqualTo("PAID");
        for (boolean manager : List.of(false, true)) {
            var preview = corrections.preview(reference, manager);
            assertThat(preview.canCancel()).isFalse();
            assertThat(preview.retainedCharges()).isEqualByComparingTo("0");
            assertThat(preview.refundAmount()).isEqualByComparingTo("105");
            assertThatThrownBy(() -> corrections.cancel(reference, ordinaryCancellation, manager))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                    .hasMessageContaining("full refund");
        }
        acceptance.advance(reference);
        acceptance.advance(reference);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT refund_amount FROM payments WHERE id=?",
                                BigDecimal.class,
                                payment))
                .isEqualByComparingTo("105");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT order_status FROM orders WHERE id=?", String.class, order))
                .isEqualTo("CANCELLED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT payment_status FROM payments WHERE id=?",
                                String.class,
                                payment))
                .isEqualTo("REFUND_PENDING");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM order_corrections WHERE order_id=? AND"
                                        + " kind='CANCEL'",
                                Long.class,
                                order))
                .isEqualTo(1);
        assertThat(
                        jdbc.queryForObject(
                                "SELECT booked_count FROM pickup_slots WHERE id=?",
                                Integer.class,
                                sourceSlot))
                .isZero();
        doThrow(new AccessDeniedException("Branch configuration permission required"))
                .when(staff)
                .requirePermission(PermissionName.BRANCH_MANAGE);
        doThrow(new AccessDeniedException("Branch not assigned"))
                .when(staff)
                .requireBranchAccess(target);
        UUID pauseToken = acceptance.settings(source).pauseToken();
        assertThat(pauseToken).isNotNull();
        assertThat(acceptance.settings(source))
                .isEqualTo(
                        new OrderAcceptance.Settings(
                                false,
                                null,
                                true,
                                List.of(),
                                pauseToken,
                                acceptance.settings(source).lastTimeoutAt()));
        assertThatThrownBy(() -> acceptance.settings(target))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> acceptance.resume(target, pauseToken))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> acceptance.configure(source, null))
                .isInstanceOf(AccessDeniedException.class);
        acceptance.resume(source, pauseToken);
        assertThat(branches.isOrderAcceptancePaused(source)).isFalse();
    }

    @Test
    void anotherTimeoutInvalidatesAnAlreadyReviewedPause() {
        enrollAcceptance();
        var nextOrder = reference + "-NEXT";
        jdbc.update(
                """
INSERT INTO orders(order_number,branch_id,pickup_slot_id,customer_name,customer_phone,
    pickup_type,order_status,subtotal,total_amount,reservation_expires_at)
SELECT ?,branch_id,pickup_slot_id,customer_name,customer_phone,pickup_type,order_status,subtotal,total_amount,reservation_expires_at
FROM orders WHERE id=?
""",
                nextOrder,
                order);
        jdbc.update(
                """
INSERT INTO paid_order_acceptance(order_id,branch_id,opened_at,deadline,next_action_at,
    duty_lead_id,backup_id,manager_id)
SELECT o.id,a.branch_id,clock_timestamp()-interval '4 minutes',clock_timestamp()-interval '1 second',
    clock_timestamp()-interval '1 second',a.duty_lead_id,a.backup_id,a.manager_id
FROM orders o JOIN paid_order_acceptance a ON a.order_id=? WHERE o.order_number=?
""",
                order,
                nextOrder);
        jdbc.update(
                "UPDATE paid_order_acceptance SET deadline=clock_timestamp()-interval '1 second'"
                        + " WHERE order_id=?",
                order);
        acceptance.advance(reference);
        UUID oldPause = acceptance.settings(source).pauseToken();
        acceptance.advance(nextOrder);
        UUID newPause = acceptance.settings(source).pauseToken();
        assertThat(newPause).isNotNull().isNotEqualTo(oldPause);
        assertThatThrownBy(() -> acceptance.resume(source, oldPause))
                .hasMessageContaining("409 CONFLICT");
        assertThat(branches.isOrderAcceptancePaused(source)).isTrue();
        acceptance.resume(source, newPause);
        assertThat(branches.isOrderAcceptancePaused(source)).isFalse();
    }

    @Test
    void ordinaryCancellationBeforeTimeoutKeepsItsOriginalRefund() {
        jdbc.update("UPDATE orders SET convenience_fee=5,total_amount=105 WHERE id=?", order);
        jdbc.update("UPDATE payments SET amount=105 WHERE id=?", payment);
        enrollAcceptance();
        var cancellation = cancel(UUID.randomUUID());
        corrections.cancel(reference, cancellation, false);
        jdbc.update(
                "UPDATE paid_order_acceptance SET deadline=clock_timestamp()-interval '1 second', "
                        + "next_action_at=clock_timestamp()-interval '1 second' WHERE order_id=?",
                order);

        acceptance.advance(reference);

        assertThat(branches.isOrderAcceptancePaused(source)).isFalse();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT state FROM paid_order_acceptance WHERE order_id=?",
                                String.class,
                                order))
                .isEqualTo("CANCELLED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT refund_amount FROM payments WHERE id=?",
                                BigDecimal.class,
                                payment))
                .isEqualByComparingTo("100");
    }

    @Test
    void staffDeclineNotifiesCustomerOfReasonAndRequestsFullRefundOnce() {
        doReturn(true).when(customerNotifications).enabled();
        jdbc.update("UPDATE orders SET convenience_fee=5,total_amount=105 WHERE id=?", order);
        jdbc.update("UPDATE payments SET amount=105 WHERE id=?", payment);
        enrollAcceptance();
        var key = UUID.randomUUID();
        var command = new OrderAcceptance.Command("DECLINE", "Kitchen equipment unavailable");
        assertThat(acceptance.decide(reference, key, command).state()).isEqualTo("DECLINED");
        assertThat(acceptance.decide(reference, key, command).state()).isEqualTo("DECLINED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT refund_amount FROM payments WHERE id=? AND"
                                        + " payment_status='REFUND_PENDING'",
                                BigDecimal.class,
                                payment))
                .isEqualByComparingTo("105");
        assertThat(
                        jdbc.queryForList(
                                "SELECT message FROM customer_notification_events WHERE target_id=?"
                                        + " AND title='Order cancelled'",
                                String.class,
                                reference))
                .singleElement()
                .satisfies(
                        message ->
                                assertThat(message)
                                        .contains(
                                                "Kitchen equipment unavailable",
                                                "full refund",
                                                "awaiting provider confirmation"));
    }

    /** An actual committed delivery reservation, including the delivery charge. */
    private void preparePaidDelivery() {
        jdbc.update(
                """
WITH zone AS (
    INSERT INTO delivery_zones(branch_id,locality_key,postal_code,opens_at,closes_at,active,rider_paused)
    VALUES (?,'hazratganj','226001','10:00','20:00',true,false) RETURNING id
), window_row AS (
    INSERT INTO delivery_capacity_windows(zone_id,service_date,starts_at,ends_at,rider_capacity,reserved_count,paused)
    SELECT id,current_date,'11:00','12:00',2,1,false FROM zone RETURNING id
), hold AS (
    INSERT INTO delivery_rider_holds(hold_key,window_id,request_fingerprint,state,expires_at)
    SELECT ?,id,repeat('0',64),'COMMITTED',clock_timestamp()+interval '10 minutes' FROM window_row
    RETURNING hold_key,window_id
)
UPDATE orders SET fulfillment_type='DELIVERY',pickup_slot_id=NULL,pickup_type=NULL,
    priority_charge=0,admin_override=false,delivery_fee=25,total_amount=125,
    delivery_window_id=hold.window_id,delivery_hold_key=hold.hold_key,
    delivery_address_line='Test address',delivery_locality='Hazratganj',delivery_postal_code='226001'
FROM hold WHERE orders.id=?
""",
                source,
                "delivery-" + UUID.randomUUID(),
                order);
        jdbc.update("UPDATE pickup_slots SET booked_count=0 WHERE id=?", sourceSlot);
        jdbc.update("UPDATE payments SET amount=125 WHERE id=?", payment);
        enrollAcceptance();
    }

    private void assertDeliveryRefundAndReleasedCapacity() {
        assertThat(
                        jdbc.queryForObject(
                                "SELECT refund_amount FROM payments WHERE id=? AND"
                                        + " payment_status='REFUND_PENDING'",
                                BigDecimal.class,
                                payment))
                .isEqualByComparingTo("125");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT order_status FROM orders WHERE id=?", String.class, order))
                .isEqualTo("CANCELLED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT h.state FROM delivery_rider_holds h JOIN orders o ON"
                                        + " o.delivery_hold_key=h.hold_key WHERE o.id=?",
                                String.class,
                                order))
                .isEqualTo("RELEASED");
        assertThat(
                        jdbc.queryForObject(
                                "SELECT w.reserved_count FROM delivery_capacity_windows w JOIN"
                                        + " orders o ON o.delivery_window_id=w.id WHERE o.id=?",
                                Integer.class,
                                order))
                .isZero();
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM order_corrections WHERE order_id=?"
                                        + " AND kind='CANCEL'",
                                Integer.class,
                                order))
                .isOne();
    }

    @Test
    void deliveryDeclineRefundsDeliveryFeeAndReleasesRiderCapacityOnce() {
        preparePaidDelivery();
        var request = UUID.randomUUID();
        var decision = new OrderAcceptance.Command("DECLINE", "Kitchen unavailable");
        assertThat(acceptance.decide(reference, request, decision).state()).isEqualTo("DECLINED");
        assertThat(acceptance.decide(reference, request, decision).state()).isEqualTo("DECLINED");
        assertDeliveryRefundAndReleasedCapacity();
    }

    @Test
    void deliveryTimeoutRefundsDeliveryFeeAndReleasesRiderCapacityOnce() {
        preparePaidDelivery();
        jdbc.update(
                "UPDATE paid_order_acceptance SET deadline=clock_timestamp()-interval '1 second',"
                        + " next_action_at=clock_timestamp()-interval '1 second' WHERE order_id=?",
                order);
        acceptance.advance(reference);
        acceptance.advance(reference);
        acceptance.advance(reference);
        assertDeliveryRefundAndReleasedCapacity();
    }

    @Test
    void distinctOrdersSharingADeclineRequestKeyReceiveDistinctRefundReferences() {
        enrollAcceptance();
        var key = UUID.randomUUID();
        var decline = new OrderAcceptance.Command("DECLINE", "No capacity");
        assertThat(acceptance.decide(reference, key, decline).state()).isEqualTo("DECLINED");
        long firstPayment = payment;

        setup();
        enrollAcceptance();
        assertThat(acceptance.decide(reference, key, decline).state()).isEqualTo("DECLINED");
        assertThat(acceptance.decide(reference, key, decline).state()).isEqualTo("DECLINED");
        assertThat(
                        jdbc.queryForList(
                                "SELECT refund_reference_id FROM payments WHERE id IN (?,?) AND"
                                        + " payment_status='REFUND_PENDING'",
                                String.class,
                                firstPayment,
                                payment))
                .hasSize(2)
                .doesNotHaveDuplicates();
    }

    @Test
    void pickupQueueAndAlertsWaitForAcceptance() {
        ((AdjustableClock) clock).setInstant(Instant.parse("2026-10-05T12:35:00Z"));
        var beforePickup = java.time.LocalDateTime.of(2026, 10, 5, 17, 45);
        var pickupStart = java.time.LocalDateTime.of(2026, 10, 5, 18, 0);
        var event =
                new com.gokulsweets.restaurant.staff.notification.StaffOrderAlerts.Event(
                        1,
                        order,
                        reference,
                        source,
                        "PREPARATION_OVERDUE",
                        "Start preparation",
                        "The kitchen can start",
                        pickupStart,
                        NOW);
        assertThat(orders.countConfirmedPickupsForPreparation(source)).isEqualTo(1);
        assertThat(
                        orders.countOverdueConfirmedOrders(
                                source,
                                com.gokulsweets.restaurant.order.enums.OrderStatus.CONFIRMED,
                                pickupStart.toLocalDate(),
                                pickupStart.toLocalTime()))
                .isEqualTo(1);

        enrollAcceptance();
        assertThat(orders.countConfirmedPickupsForPreparation(source)).isZero();
        assertThat(
                        orders.countOverdueConfirmedOrders(
                                source,
                                com.gokulsweets.restaurant.order.enums.OrderStatus.CONFIRMED,
                                pickupStart.toLocalDate(),
                                pickupStart.toLocalTime()))
                .isZero();
        assertThat(staffAlerts.actionable(event)).isFalse();
        acceptance.decide(reference, UUID.randomUUID(), new OrderAcceptance.Command("ACCEPT", ""));
        assertThat(staffAlerts.actionable(event)).isTrue();
        assertThat(orders.countConfirmedPickupsForPreparation(source)).isEqualTo(1);
        assertThat(
                        orders.countOverdueConfirmedOrders(
                                source,
                                com.gokulsweets.restaurant.order.enums.OrderStatus.CONFIRMED,
                                pickupStart.toLocalDate(),
                                pickupStart.toLocalTime()))
                .isEqualTo(1);
        assertThat(
                        orders.countPreparationQueueCandidates(
                                source,
                                com.gokulsweets.restaurant.order.enums.OrderStatus.CONFIRMED,
                                com.gokulsweets.restaurant.order.enums.PickupType.NORMAL,
                                pickupStart.toLocalDate(),
                                pickupStart.toLocalTime(),
                                com.gokulsweets.restaurant.order.enums.PickupType.PRIORITY,
                                pickupStart.toLocalDate(),
                                pickupStart.toLocalTime(),
                                com.gokulsweets.restaurant.order.enums.PickupType.ADMIN_OVERRIDE,
                                pickupStart.toLocalDate(),
                                pickupStart.toLocalTime(),
                                beforePickup.toLocalDate()))
                .isEqualTo(1);
    }

    @Test
    void concurrentAcceptAndDeclineCommitOnlyOneWinner() throws Exception {
        enrollAcceptance();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var accept =
                    executor.submit(
                            () ->
                                    acceptance.decide(
                                            reference,
                                            UUID.randomUUID(),
                                            new OrderAcceptance.Command("ACCEPT", "")));
            var decline =
                    executor.submit(
                            () ->
                                    acceptance.decide(
                                            reference,
                                            UUID.randomUUID(),
                                            new OrderAcceptance.Command("DECLINE", "No capacity")));
            assertThat(accept.get(10, TimeUnit.SECONDS).state())
                    .isEqualTo(decline.get(10, TimeUnit.SECONDS).state());
        }
        assertThat(
                        jdbc.queryForObject(
                                "SELECT count(*) FROM paid_order_acceptance_decisions WHERE"
                                        + " order_id=?",
                                Long.class,
                                order))
                .isEqualTo(1);
    }

    @Test
    void missedLeadAndBackupEscalateExactlyOnceInSequence() {
        enrollAcceptance();
        jdbc.update(
                "UPDATE paid_order_acceptance SET next_action_at=clock_timestamp()-interval '1"
                        + " second' WHERE order_id=?",
                order);
        acceptance.advance(reference);
        acceptance.advance(reference);
        assertThat(acceptance.queue(source))
                .singleElement()
                .satisfies(row -> assertThat(row.stage()).isEqualTo(1));
        jdbc.update(
                "UPDATE paid_order_acceptance SET next_action_at=clock_timestamp()-interval '1"
                        + " second' WHERE order_id=?",
                order);
        acceptance.advance(reference);
        assertThat(acceptance.queue(source))
                .singleElement()
                .satisfies(row -> assertThat(row.stage()).isEqualTo(2));
        assertThat(
                        jdbc.queryForList(
                                "SELECT stage FROM paid_order_acceptance_escalations WHERE"
                                        + " order_id=? ORDER BY stage",
                                Integer.class,
                                order))
                .containsExactly(0, 1, 2);
    }
}
