package com.gokulsweets.restaurant.order;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.gokulsweets.restaurant.branch.Branch;
import com.gokulsweets.restaurant.config.ApplicationClock;
import com.gokulsweets.restaurant.delivery.DeliveryPreparationQueue;
import com.gokulsweets.restaurant.order.config.PreparationWindowProperties;
import com.gokulsweets.restaurant.order.entity.Order;
import com.gokulsweets.restaurant.order.enums.FulfillmentType;
import com.gokulsweets.restaurant.order.enums.OrderStatus;
import com.gokulsweets.restaurant.order.enums.PickupType;
import com.gokulsweets.restaurant.order.repository.OrderRepository;
import com.gokulsweets.restaurant.order.service.AdminOrderQueryService;
import com.gokulsweets.restaurant.order.service.PreparationEligibilityService;
import com.gokulsweets.restaurant.payment.repository.PaymentRepository;
import com.gokulsweets.restaurant.pickup.PickupSlot;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageImpl;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@SpringBootTest
@Transactional
class AdminDeliveryOrderViewIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired ApplicationClock clock;
    @Autowired OrderRepository persistedOrders;
    @Autowired DeliveryPreparationQueue persistedQueue;
    @Autowired PreparationEligibilityService eligibility;
    @Autowired jakarta.persistence.EntityManager entityManager;

    @Test
    void orderPageReadsOnlyLatestIdStatusAndNeverAnotherOrdersPayment() {
        String key = UUID.randomUUID().toString();
        long branchId =
                jdbc.queryForObject(
                        "INSERT INTO branches(code,name) VALUES(?,'Growth test') RETURNING id",
                        Long.class,
                        key);
        long slotId =
                jdbc.queryForObject(
                        "INSERT INTO pickup_slots(branch_id,slot_date,start_time,end_time,capacity)"
                                + " VALUES(?,CURRENT_DATE,'10:00','11:00',100) RETURNING id",
                        Long.class,
                        branchId);
        long id =
                jdbc.queryForObject(
                        "INSERT INTO"
                            + " orders(order_number,branch_id,pickup_slot_id,customer_name,customer_phone,pickup_type,order_status,reservation_expires_at)"
                            + " VALUES(?,?,?,'Test','9999999999','NORMAL','CONFIRMED',CURRENT_TIMESTAMP+interval"
                            + " '1 hour') RETURNING id",
                        Long.class,
                        key,
                        branchId,
                        slotId);
        long other =
                jdbc.queryForObject(
                        "INSERT INTO"
                            + " orders(order_number,branch_id,pickup_slot_id,customer_name,customer_phone,pickup_type,order_status,reservation_expires_at)"
                            + " VALUES(?,?,?,'Test','9999999999','NORMAL','CONFIRMED',CURRENT_TIMESTAMP+interval"
                            + " '1 hour') RETURNING id",
                        Long.class,
                        key + "X",
                        branchId,
                        slotId);
        jdbc.update(
                "INSERT INTO payments(order_id,provider,amount,payment_status,created_at) SELECT"
                        + " ?,'PHONEPE',100,'FAILED',CURRENT_TIMESTAMP+interval '1 day' FROM"
                        + " generate_series(1,1000)",
                id);
        jdbc.update(
                "INSERT INTO payments(order_id,provider,amount,payment_status,created_at)"
                        + " VALUES(?,'PHONEPE',100,'PAID',CURRENT_TIMESTAMP-interval '1"
                        + " day'),(?,'PHONEPE',100,'FAILED',CURRENT_TIMESTAMP)",
                id,
                other);
        var branch = new Branch();
        branch.setId(branchId);
        branch.setName("Growth test");
        var slot = new PickupSlot();
        slot.setSlotDate(LocalDate.now());
        slot.setStartTime(LocalTime.of(10, 0));
        slot.setEndTime(LocalTime.of(11, 0));
        var order = new Order();
        order.setId(id);
        order.setOrderNumber(key);
        order.setBranch(branch);
        order.setPickupSlot(slot);
        order.setPickupType(PickupType.NORMAL);
        order.setOrderStatus(OrderStatus.CONFIRMED);
        var repo = mock(OrderRepository.class);
        when(repo.findByBranchId(eq(branchId), any())).thenReturn(new PageImpl<>(List.of(order)));
        var payments = mock(PaymentRepository.class);
        var service =
                new AdminOrderQueryService(
                        repo,
                        payments,
                        mock(StaffAuthorizationService.class),
                        mock(PreparationEligibilityService.class),
                        new PreparationWindowProperties(),
                        clock,
                        jdbc,
                        mock(DeliveryPreparationQueue.class));
        assertThat(service.getOrders(branchId, null, 0, 20).orders().getFirst().paymentStatus())
                .isEqualTo(com.gokulsweets.restaurant.payment.enums.PaymentStatus.PAID);
        verifyNoInteractions(payments);
        jdbc.update(
                "UPDATE payments SET payment_status='REFUNDED' WHERE id=(SELECT MAX(id) FROM"
                        + " payments WHERE order_id=?)",
                id);
        assertThat(service.getOrders(branchId, null, 0, 20).orders().getFirst().paymentStatus())
                .isEqualTo(com.gokulsweets.restaurant.payment.enums.PaymentStatus.REFUNDED);
    }

    @Test
    void staffDetailAndListShowDeliveryWithoutDereferencingPickupSlot() {
        String key = UUID.randomUUID().toString().substring(0, 8);
        Long branchId =
                jdbc.queryForObject(
                        "INSERT INTO branches(code, name) VALUES (?, ?) RETURNING id",
                        Long.class,
                        "ADV-" + key,
                        "Branch " + key);
        Long zoneId =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_zones(branch_id, locality_key, postal_code, opens_at, closes_at)
VALUES (?, 'hazratganj', '226001', '10:00', '20:00') RETURNING id
""",
                        Long.class,
                        branchId);
        Long windowId =
                jdbc.queryForObject(
                        """
INSERT INTO delivery_capacity_windows(zone_id, service_date, starts_at, ends_at, rider_capacity,reserved_count)
VALUES (?, ?, ?, ?, 2,2) RETURNING id
""",
                        Long.class,
                        zoneId,
                        LocalDate.of(2026, 10, 1),
                        LocalTime.of(11, 0),
                        LocalTime.of(12, 0));
        String legacy = "ADV-" + key;
        String planned = "ADV-P-" + key;
        jdbc.update(
                """
INSERT INTO delivery_rider_holds(hold_key,window_id,request_fingerprint,expires_at)
VALUES (?, ?, repeat('0',64), CURRENT_TIMESTAMP+interval '15 minutes'),
       (?, ?, repeat('0',64), CURRENT_TIMESTAMP+interval '15 minutes')
""",
                legacy,
                windowId,
                planned,
                windowId);
        jdbc.update(
                """
INSERT INTO orders(order_number,branch_id,customer_name,customer_phone,total_amount,order_status,
                   reservation_expires_at,fulfillment_type,delivery_window_id,delivery_hold_key,
                   delivery_address_line,delivery_locality,delivery_postal_code)
VALUES (?,?,'Customer','9999999999',10,'PENDING_PAYMENT',CURRENT_TIMESTAMP+interval '10 minutes',
        'DELIVERY',?,?,'12 Main Road','Hazratganj','226001'),
       (?,?,'Customer','9999999999',10,'PENDING_PAYMENT',CURRENT_TIMESTAMP+interval '10 minutes',
        'DELIVERY',?,?,'12 Main Road','Hazratganj','226001')
""",
                legacy,
                branchId,
                windowId,
                legacy,
                planned,
                branchId,
                windowId,
                planned);
        jdbc.update(
                """
UPDATE orders SET delivery_promise_start='11:35',delivery_promise_end='11:55',
    delivery_prepare_at='2026-10-01 10:35',delivery_planned_ready_at='2026-10-01 10:50',
    delivery_ready_deadline='2026-10-01 11:45'
WHERE order_number=?
""",
                planned);
        var service =
                new AdminOrderQueryService(
                        persistedOrders,
                        mock(PaymentRepository.class),
                        mock(StaffAuthorizationService.class),
                        mock(PreparationEligibilityService.class),
                        new PreparationWindowProperties(),
                        clock,
                        jdbc,
                        mock(DeliveryPreparationQueue.class));

        var detail = service.getOrder(legacy);
        assertThat(detail.pickupDate()).isNull();
        assertThat(detail.deliveryDate()).isEqualTo(LocalDate.of(2026, 10, 1));
        assertThat(detail.deliveryAddressLine()).isEqualTo("12 Main Road");
        assertThat(detail.deliveryStartTime()).isEqualTo(LocalTime.of(11, 0));
        assertThat(detail.deliveryEndTime()).isEqualTo(LocalTime.of(12, 0));
        var plannedDetail = service.getOrder(planned);
        assertThat(plannedDetail.pickupDate()).isNull();
        assertThat(plannedDetail.deliveryStartTime()).isEqualTo(LocalTime.of(11, 35));
        assertThat(plannedDetail.deliveryEndTime()).isEqualTo(LocalTime.of(11, 55));
        var summaries = service.getOrders(branchId, null, 0, 10).orders();
        assertThat(summaries).hasSize(2);
        assertThat(summaries)
                .allSatisfy(
                        summary ->
                                assertThat(summary.fulfillmentType())
                                        .isEqualTo(FulfillmentType.DELIVERY));
        assertThat(summaries)
                .filteredOn(summary -> summary.orderNumber().equals(legacy))
                .singleElement()
                .satisfies(
                        summary -> {
                            assertThat(summary.deliveryStartTime()).isEqualTo(LocalTime.of(11, 0));
                            assertThat(summary.deliveryEndTime()).isEqualTo(LocalTime.of(12, 0));
                        });
        assertThat(summaries)
                .filteredOn(summary -> summary.orderNumber().equals(planned))
                .singleElement()
                .satisfies(
                        summary -> {
                            assertThat(summary.deliveryStartTime()).isEqualTo(LocalTime.of(11, 35));
                            assertThat(summary.deliveryEndTime()).isEqualTo(LocalTime.of(11, 55));
                        });

        // The later arrival needs to leave earlier; kitchen urgency follows ready time.
        jdbc.update("UPDATE orders SET order_status='CONFIRMED' WHERE branch_id=?", branchId);
        entityManager.clear();
        var queueClock = mock(ApplicationClock.class);
        when(queueClock.now()).thenReturn(LocalDateTime.of(2026, 10, 1, 11, 5));
        var queueService =
                new AdminOrderQueryService(
                        persistedOrders,
                        mock(PaymentRepository.class),
                        mock(StaffAuthorizationService.class),
                        eligibility,
                        new PreparationWindowProperties(),
                        queueClock,
                        jdbc,
                        persistedQueue);
        var queue = queueService.getPreparationQueue(branchId, 1);
        assertThat(queue.orders()).extracting(item -> item.orderNumber()).containsExactly(planned);
        assertThat(queue.hasMore()).isTrue();
    }

    @Test
    void pickupStaffViewDoesNotQueryAWindowWithNullId() {
        var branch = new Branch();
        branch.setId(10L);
        branch.setName("Pickup branch");
        var slot = new PickupSlot();
        slot.setSlotDate(LocalDate.of(2026, 10, 1));
        slot.setStartTime(LocalTime.of(11, 0));
        slot.setEndTime(LocalTime.of(12, 0));
        var order = new Order();
        order.setId(55L);
        order.setOrderNumber("ADV-PICKUP");
        order.setBranch(branch);
        order.setPickupSlot(slot);
        order.setPickupType(PickupType.NORMAL);
        order.setOrderStatus(OrderStatus.PENDING_PAYMENT);
        var repo = mock(OrderRepository.class);
        when(repo.findDetailedByOrderNumber("ADV-PICKUP")).thenReturn(Optional.of(order));
        when(repo.findByBranchId(eq(10L), any())).thenReturn(new PageImpl<>(List.of(order)));
        var service =
                new AdminOrderQueryService(
                        repo,
                        mock(PaymentRepository.class),
                        mock(StaffAuthorizationService.class),
                        mock(PreparationEligibilityService.class),
                        new PreparationWindowProperties(),
                        clock,
                        jdbc,
                        mock(DeliveryPreparationQueue.class));

        assertThat(service.getOrder("ADV-PICKUP").pickupDate())
                .isEqualTo(LocalDate.of(2026, 10, 1));
        assertThat(service.getOrders(10L, null, 0, 10).orders().getFirst().deliveryDate()).isNull();
    }
}
