package com.gokulsweets.restaurant.order.service;

import com.gokulsweets.restaurant.delivery.DeliveryOrderCreationService;
import com.gokulsweets.restaurant.delivery.DeliveryRiderHoldService;
import com.gokulsweets.restaurant.inventory.service.OrderInventoryReservationService;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.entity.Order;
import com.gokulsweets.restaurant.order.enums.FulfillmentType;
import com.gokulsweets.restaurant.order.enums.OrderStatus;
import com.gokulsweets.restaurant.order.enums.PickupType;
import com.gokulsweets.restaurant.order.repository.OrderRepository;
import com.gokulsweets.restaurant.payment.repository.PaymentRepository;
import com.gokulsweets.restaurant.pickup.service.PickupSlotReservationService;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.UUID;

/** Backend checkout reservation expiry processor contract and implementation. */
@Service
@RequiredArgsConstructor
@Slf4j
public class CheckoutReservationExpiryProcessor {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Kolkata");

    private final OrderRepository orderRepository;

    private final PaymentRepository paymentRepository;

    private final PickupSlotReservationService pickupSlotReservationService;

    private final OrderInventoryReservationService orderInventoryReservationService;

    private final DeliveryRiderHoldService deliveryRiderHolds;

    /**
     * Expires reservation.
     *
     * @param orderNumber the order number
     * @return the expire reservation result
     */
    @Transactional
    public boolean expireReservation(String orderNumber) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        CheckoutReservationExpiryProcessor.class, "expireReservation(String)");
        try {
            Order order = orderRepository.findForUpdate(orderNumber).orElse(null);
            if (order == null) {
                return false;
            }
            if (order.getOrderStatus() != OrderStatus.PENDING_PAYMENT) {
                return false;
            }
            LocalDateTime expiresAt = order.getReservationExpiresAt();
            if (expiresAt == null) {
                log.warn(
                        "Pending order has no reservation expiry: orderId={}, orderNumber={}",
                        order.getId(),
                        order.getOrderNumber());
                return false;
            }
            LocalDateTime now = LocalDateTime.now(BUSINESS_ZONE);
            if (expiresAt.isAfter(now)) {
                return false;
            }
            return releaseUnpaidReservation(order, "Checkout reservation expired.");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    CheckoutReservationExpiryProcessor.class,
                    "expireReservation(String)");
        }
    }

    /**
     * Releases a delivery hold after the creating browser discards a stale checkout result. The
     * release key is bound to one order and works after sign-out. Payment creation and release use
     * the same order lock so an existing payment remains under payment ownership.
     *
     * @param orderNumber order reference returned by checkout
     * @param releaseKey the random key originally supplied by that checkout attempt
     * @return whether this call released the matching reservation
     */
    @Transactional
    public boolean abandonDeliveryReservation(String orderNumber, UUID releaseKey) {
        final long started =
                MethodTiming.start(
                        CheckoutReservationExpiryProcessor.class,
                        "abandonDeliveryReservation(String,UUID)");
        try {
            if (releaseKey == null || releaseKey.version() != 4 || releaseKey.variant() != 2)
                return false;
            var order = orderRepository.findForUpdate(orderNumber).orElse(null);
            if (order == null
                    || order.getFulfillmentType() != FulfillmentType.DELIVERY
                    || order.getDeliveryReleaseKeyHash() == null) return false;
            String candidate = DeliveryOrderCreationService.digest(releaseKey.toString());
            if (MessageDigest.isEqual(
                    order.getDeliveryReleaseKeyHash().getBytes(StandardCharsets.US_ASCII),
                    candidate.getBytes(StandardCharsets.US_ASCII))) {
                return releaseUnpaidReservation(order, "Delivery checkout was abandoned.");
            }
            return false;
        } finally {
            MethodTiming.finish(
                    started,
                    CheckoutReservationExpiryProcessor.class,
                    "abandonDeliveryReservation(String,UUID)");
        }
    }

    /**
     * Cancels and releases capacity and inventory for a locked order without a payment attempt.
     *
     * @param order pending checkout under the caller's order lock
     * @param reason the stock release reason written to the audit trail
     * @return whether the reservation was released
     */
    private boolean releaseUnpaidReservation(Order order, String reason) {
        final long started =
                MethodTiming.start(
                        CheckoutReservationExpiryProcessor.class,
                        "releaseUnpaidReservation(Order,String)");
        try {
            if (order.getOrderStatus() != OrderStatus.PENDING_PAYMENT
                    || paymentRepository.existsByOrderId(order.getId())) return false;
            if (order.getFulfillmentType() == FulfillmentType.DELIVERY) {
                if (!deliveryRiderHolds.release(order.getDeliveryHoldKey()))
                    throw new IllegalStateException(
                            "Delivery rider reservation is missing during release.");
            } else {
                releasePickupCapacity(order.getPickupType(), order.getPickupSlot().getId());
            }
            orderInventoryReservationService.releasePendingOrderHolds(
                    order.getOrderNumber(), reason);
            order.setOrderStatus(OrderStatus.CANCELLED);
            // Keep the digest so recovery can distinguish a closed order from an in-flight request.
            orderRepository.saveAndFlush(order);
            log.info(
                    "Checkout reservation released: orderId={}, orderNumber={}, fulfillmentType={},"
                            + " reservationExpiresAt={}",
                    order.getId(),
                    order.getOrderNumber(),
                    order.getFulfillmentType(),
                    order.getReservationExpiresAt());
            return true;
        } finally {
            MethodTiming.finish(
                    started,
                    CheckoutReservationExpiryProcessor.class,
                    "releaseUnpaidReservation(Order,String)");
        }
    }

    /**
     * Releases pickup capacity.
     *
     * @param pickupType the pickup type
     * @param slotId the slot id
     */
    private void releasePickupCapacity(PickupType pickupType, Long slotId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        CheckoutReservationExpiryProcessor.class,
                        "releasePickupCapacity(PickupType,Long)");
        try {
            switch (pickupType) {
                case NORMAL -> pickupSlotReservationService.releaseNormalCapacity(slotId);
                case PRIORITY -> pickupSlotReservationService.releasePriorityCapacity(slotId);
                case ADMIN_OVERRIDE ->
                        log.warn(
                                "Expired customer checkout unexpectedly uses ADMIN_OVERRIDE:"
                                        + " pickupSlotId={}",
                                slotId);
            }
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    CheckoutReservationExpiryProcessor.class,
                    "releasePickupCapacity(PickupType,Long)");
        }
    }
}
