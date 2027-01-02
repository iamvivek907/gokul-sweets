package com.gokulsweets.restaurant.order.correction;

import com.gokulsweets.restaurant.customer.notification.CustomerNotificationInbox;
import com.gokulsweets.restaurant.inventory.service.OrderInventoryLifecycleService;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.entity.Order;
import com.gokulsweets.restaurant.order.enums.*;
import com.gokulsweets.restaurant.order.repository.OrderRepository;
import com.gokulsweets.restaurant.payment.entity.Payment;
import com.gokulsweets.restaurant.payment.enums.PaymentStatus;
import com.gokulsweets.restaurant.payment.repository.PaymentRepository;
import com.gokulsweets.restaurant.pickup.repository.PickupSlotRepository;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.PermissionName;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

/** Coordinates order correction operations. */
@Service
@RequiredArgsConstructor
public class OrderCorrectionService {

    private final OrderRepository orders;

    private final PaymentRepository payments;

    private final PickupSlotRepository slots;

    private final OrderInventoryLifecycleService inventory;

    private final com.gokulsweets.restaurant.inventory.service.OrderInventoryReservationService
            reservations;

    private final com.gokulsweets.restaurant.order.service.OrderValidationService validation;

    private final com.gokulsweets.restaurant.order.service.OrderCalculationService calculation;

    private final com.gokulsweets.restaurant.loyalty.LoyaltyService loyalty;

    private final com.gokulsweets.restaurant.delivery.DeliveryRiderHoldService delivery;

    private final StaffAuthorizationService staff;

    private final CustomerNotificationInbox notifications;

    private final com.gokulsweets.restaurant.staff.notification.StaffOrderAlerts staffAlerts;

    private final JdbcTemplate jdbc;

    private final Clock inventoryClock;

    private final com.gokulsweets.restaurant.order.service.PreparationEligibilityService
            preparation;

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static final Set<OrderStatus> CANCEL =
            Set.of(
                    OrderStatus.CONFIRMED,
                    OrderStatus.PREPARING,
                    OrderStatus.READY_FOR_PICKUP,
                    OrderStatus.READY_FOR_DELIVERY,
                    OrderStatus.PICKUP_WINDOW_EXPIRED);

    /**
     * Immutable summary data contract.
     *
     * @param orderNumber the order number
     * @param branchName the branch name
     * @param serverTime the server time
     * @param cancellationDeadline the cancellation deadline
     * @param canCancel the can cancel
     * @param canTransfer the can transfer
     * @param refundAmount the refund amount
     * @param retainedCharges the retained charges
     * @param refundStatus the refund status
     * @param refundReferenceId the merchant refund request reference
     * @param providerRefundId the payment provider refund identifier
     * @param refundProvider the payment provider name
     * @param refundReviewRequired the refund review required
     * @param explanation the explanation
     */
    public record Summary(
            String orderNumber,
            String branchName,
            Instant serverTime,
            Instant cancellationDeadline,
            boolean canCancel,
            boolean canTransfer,
            BigDecimal refundAmount,
            BigDecimal retainedCharges,
            String refundStatus,
            String refundReferenceId,
            String providerRefundId,
            String refundProvider,
            boolean refundReviewRequired,
            String explanation) {}

    /**
     * Immutable cancellation data contract.
     *
     * @param requestKey the request key
     * @param reason the reason
     * @param acceptedRefundAmount the accepted refund amount
     * @param acceptedRetainedCharges the accepted retained charges
     */
    public record Cancellation(
            UUID requestKey,
            String reason,
            BigDecimal acceptedRefundAmount,
            BigDecimal acceptedRetainedCharges) {}

    /**
     * Immutable transfer data contract.
     *
     * @param requestKey the request key
     * @param targetBranchId the target branch id
     * @param targetSlotId the target slot id
     * @param reason the reason
     */
    public record Transfer(
            UUID requestKey, long targetBranchId, long targetSlotId, String reason) {}

    /**
     * Returns locked information for order correction.
     *
     * @param number the number supplied to this method
     * @return the {@code Order} result
     */
    private Order locked(String number) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(OrderCorrectionService.class, "locked(String)");
        try {
            return orders.findForUpdate(number.trim().toUpperCase(Locale.ROOT))
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, OrderCorrectionService.class, "locked(String)");
        }
    }

    /**
     * Previews order correction data and returns the {@code Summary} result.
     *
     * @param number the number supplied to this method
     * @param manager the manager supplied to this method
     * @return the value of {@code summary(order, manager)}
     */
    @Transactional(readOnly = true)
    public Summary preview(String number, boolean manager) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(OrderCorrectionService.class, "preview(String,boolean)");
        try {
            var order =
                    orders.findDetailedByOrderNumber(number.toUpperCase(Locale.ROOT))
                            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            if (manager) authorize(order, false);
            return summary(order, manager);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    OrderCorrectionService.class,
                    "preview(String,boolean)");
        }
    }

    /**
     * Checks authorization for order correction data.
     *
     * <p>Authorization checks include {@code changing ? PermissionName.ORDER_CANCEL :
     * PermissionName.ORDER_VIEW}, {@code PermissionName.REFUND_CREATE}.
     *
     * @param order the order supplied to this method
     * @param changing the changing supplied to this method
     */
    private void authorize(Order order, boolean changing) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(OrderCorrectionService.class, "authorize(Order,boolean)");
        try {
            staff.requireBranchAccess(order.getBranch().getId());
            staff.requirePermission(
                    changing ? PermissionName.ORDER_CANCEL : PermissionName.ORDER_VIEW);
            if (changing) staff.requirePermission(PermissionName.REFUND_CREATE);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    OrderCorrectionService.class,
                    "authorize(Order,boolean)");
        }
    }

    /**
     * Returns retained information for order correction.
     *
     * @param order the order supplied to this method
     * @return the value of {@code
     *     money(order.getPriorityCharge()).add(money(order.getDeliveryFee())).add(money(order.getConvenienceFee())).add(money(order.getPaymentFee()))}
     */
    private BigDecimal retained(Order order) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(OrderCorrectionService.class, "retained(Order)");
        try {
            return money(order.getPriorityCharge())
                    .add(money(order.getDeliveryFee()))
                    .add(money(order.getConvenienceFee()))
                    .add(money(order.getPaymentFee()));
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, OrderCorrectionService.class, "retained(Order)");
        }
    }

    /**
     * Returns money information for order correction.
     *
     * @param value the value supplied to this method
     * @return the value of {@code value == null ? BigDecimal.ZERO : value.setScale(2,
     *     java.math.RoundingMode.HALF_UP)}
     */
    private static BigDecimal money(BigDecimal value) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(OrderCorrectionService.class, "money(BigDecimal)");
        try {
            return value == null
                    ? BigDecimal.ZERO
                    : value.setScale(2, java.math.RoundingMode.HALF_UP);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, OrderCorrectionService.class, "money(BigDecimal)");
        }
    }

    /**
     * Returns captured information for order correction.
     *
     * @param order the order supplied to this method
     * @return the value of {@code
     *     payments.findByOrderIdOrderByCreatedAtDesc(order.getId()).stream().filter(p ->
     *     p.getPaymentStatus() == PaymentStatus.PAID).toList()}
     */
    private List<Payment> captured(Order order) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(OrderCorrectionService.class, "captured(Order)");
        try {
            return payments.findByOrderIdOrderByCreatedAtDesc(order.getId()).stream()
                    .filter(p -> p.getPaymentStatus() == PaymentStatus.PAID)
                    .toList();
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, OrderCorrectionService.class, "captured(Order)");
        }
    }

    /**
     * Returns summary information for order correction.
     *
     * @param order the order supplied to this method
     * @param manager the manager supplied to this method
     * @return the {@code Summary} result
     */
    private Summary summary(Order order, boolean manager) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(OrderCorrectionService.class, "summary(Order,boolean)");
        try {
            var list = payments.findByOrderIdOrderByCreatedAtDesc(order.getId());
            var paid =
                    list.stream().filter(p -> p.getPaymentStatus() == PaymentStatus.PAID).toList();
            Payment payment =
                    paid.size() == 1
                            ? paid.getFirst()
                            : list.stream()
                                    .filter(p -> p.getRefundReferenceId() != null)
                                    .findFirst()
                                    .orElse(null);
            Instant now = inventoryClock.instant();
            // Apply the kitchen's preparation policy to customer cancellation only.
            Instant deadline = null;
            if (!manager && order.getOrderStatus() == OrderStatus.CONFIRMED && paid.size() == 1) {
                var eligibility = preparation.evaluate(order, LocalDateTime.ofInstant(now, IST));
                if (eligibility.eligibleAt() != null && eligibility.pickupAt() != null) {
                    deadline = eligibility.eligibleAt().atZone(IST).toInstant();
                    var slotStart = eligibility.pickupAt().atZone(IST).toInstant();
                    if (slotStart.isBefore(deadline)) deadline = slotStart;
                }
            }
            BigDecimal fees = retained(order),
                    food = money(order.getTotalAmount()).subtract(fees).max(BigDecimal.ZERO);
            boolean timedOut = awaitingTimeoutRefund(order);
            boolean partnerBooked = hasOpenPartnerBooking(order);
            if (timedOut) {
                fees = BigDecimal.ZERO;
                food = money(order.getTotalAmount());
            }
            boolean cancel =
                    !timedOut
                            && !partnerBooked
                            && CANCEL.contains(order.getOrderStatus())
                            && paid.size() == 1
                            && (manager || deadline != null && now.isBefore(deadline));
            boolean refundRequested = payment != null && payment.getRefundReferenceId() != null;
            if (refundRequested) {
                food =
                        money(
                                payment.getRefundAmount() != null
                                        ? payment.getRefundAmount()
                                        : payment.getAmount());
                fees = money(payment.getAmount()).subtract(food).max(BigDecimal.ZERO);
            }
            String state =
                    payment != null && payment.getRefundReferenceId() != null
                            ? payment.getPaymentStatus().name()
                            : order.getOrderStatus() == OrderStatus.CANCELLED
                                            && payment != null
                                            && payment.getRefundAmount() != null
                                            && payment.getRefundAmount().signum() == 0
                                    ? "NO_REFUND_DUE"
                                    : "NOT_REQUESTED";
            return new Summary(
                    order.getOrderNumber(),
                    order.getBranch().getName(),
                    now,
                    deadline,
                    cancel,
                    manager
                            && !timedOut
                            && order.getOrderStatus() == OrderStatus.CONFIRMED
                            && order.getFulfillmentType() == FulfillmentType.PICKUP
                            && paid.size() == 1,
                    food,
                    fees,
                    state,
                    payment != null ? payment.getRefundReferenceId() : null,
                    payment != null ? payment.getProviderRefundId() : null,
                    payment != null && payment.getProvider() != null
                            ? payment.getProvider().name()
                            : null,
                    payment != null && payment.isRefundReviewRequired(),
                    timedOut
                            ? "The branch did not respond in time. A full refund is being prepared."
                            : partnerBooked
                                    ? "Contact the branch to confirm the courier release before"
                                            + " cancelling."
                                    : cancel
                                            ? "The food amount is refundable. Priority, delivery,"
                                                    + " convenience and payment processing charges,"
                                                    + " including their taxes, are not refunded."
                                            : "Customer cancellation closes when the order becomes"
                                                  + " eligible for preparation. Orders in the"
                                                  + " current slot or already being prepared cannot"
                                                  + " be cancelled by the customer. Contact the"
                                                  + " branch for help.");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    OrderCorrectionService.class,
                    "summary(Order,boolean)");
        }
    }

    /**
     * Cancels order correction data and returns the {@code Summary} result.
     *
     * <p>Reads {@code order_corrections}, {@code payments}.
     *
     * <p>Writes {@code order_corrections}.
     *
     * @param number the number supplied to this method
     * @param input the input supplied to this method
     * @param manager the manager supplied to this method
     * @return the {@code Summary} result
     */
    @Transactional
    public Summary cancel(String number, Cancellation input, boolean manager) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        OrderCorrectionService.class, "cancel(String,Cancellation,boolean)");
        try {
            var order = locked(number);
            if (manager) authorize(order, true);
            validate(
                    input == null ? null : input.requestKey(),
                    input == null ? null : input.reason());
            var previous =
                    jdbc.queryForList(
                            "SELECT kind,reason,refund_amount,retained_charges FROM"
                                    + " order_corrections WHERE order_id=? AND request_key=?",
                            order.getId(),
                            input.requestKey());
            if (!previous.isEmpty()) {
                if (!"CANCEL".equals(previous.getFirst().get("kind"))
                        || !input.reason().trim().equals(previous.getFirst().get("reason"))
                        || input.acceptedRefundAmount() == null
                        || input.acceptedRetainedCharges() == null
                        || input.acceptedRefundAmount()
                                        .compareTo(
                                                (BigDecimal)
                                                        previous.getFirst().get("refund_amount"))
                                != 0
                        || input.acceptedRetainedCharges()
                                        .compareTo(
                                                (BigDecimal)
                                                        previous.getFirst().get("retained_charges"))
                                != 0)
                    throw conflict("This request key was already used for another action.");
                return summary(order, manager);
            }
            if (order.getOrderStatus() == OrderStatus.CANCELLED
                    && Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS(SELECT 1 FROM order_corrections WHERE order_id=?"
                                            + " AND kind='CANCEL')",
                                    Boolean.class,
                                    order.getId()))) return summary(order, manager);
            if (awaitingTimeoutRefund(order)) {
                throw conflict("Branch acceptance timed out. A full refund is being prepared.");
            }
            if (hasOpenPartnerBooking(order)) {
                throw conflict(
                        "Verify the courier release in Delivery Dispatch before cancelling.");
            }
            var preview = summary(order, manager);
            if (!preview.canCancel())
                throw conflict(
                        "The cancellation window has ended or this order cannot be cancelled."
                                + " Contact the branch.");
            if (input.acceptedRefundAmount() == null
                    || input.acceptedRetainedCharges() == null
                    || input.acceptedRefundAmount().compareTo(preview.refundAmount()) != 0
                    || input.acceptedRetainedCharges().compareTo(preview.retainedCharges()) != 0)
                throw conflict("Review the current refund and retained charges before cancelling.");
            var payment = captured(order).getFirst();
            jdbc.queryForList(
                    "SELECT id FROM payments WHERE id=? FOR UPDATE", Long.class, payment.getId());
            // Waiting for the payment lock must not extend the customer's cancellation window.
            if (!manager && !inventoryClock.instant().isBefore(preview.cancellationDeadline()))
                throw conflict("The cancellation window has ended. Contact the branch.");
            if (payment.getAmount().compareTo(order.getTotalAmount()) != 0)
                throw conflict("Payment reconciliation is required before cancelling.");
            String actor = manager ? "staff:" + staff.getCurrentStaff().getId() : "customer";
            inventory.cancelOrderInventory(order.getOrderNumber(), input.reason(), actor);
            release(order);
            order.setOrderStatus(OrderStatus.CANCELLED);
            orders.saveAndFlush(order);
            payment.setRefundAmount(preview.refundAmount());
            if (preview.refundAmount().signum() > 0) {
                // Save once with the cancellation: database ids can overlap across DEV/PROD.
                payment.setRefundReferenceId("GKC-" + UUID.randomUUID());
                payment.setPaymentStatus(PaymentStatus.REFUND_PENDING);
                payment.setRefundFailureReason(null);
                payments.saveAndFlush(payment);
                notifications.paymentChanged(payment.getId());
            }
            payments.saveAndFlush(payment);
            jdbc.update(
                    "INSERT INTO"
                        + " order_corrections(order_id,request_key,kind,source_branch_id,actor,reason,refund_amount,retained_charges)"
                        + " VALUES (?,?,'CANCEL',?,?,?,?,?)",
                    order.getId(),
                    input.requestKey(),
                    order.getBranch().getId(),
                    actor,
                    input.reason().trim(),
                    preview.refundAmount(),
                    preview.retainedCharges());
            loyalty.reconcile(order.getId());
            notifications.orderReady(order.getId());
            notifications.correction(
                    order.getId(),
                    input.requestKey(),
                    "Order cancelled",
                    preview.refundAmount().signum() > 0
                            ? "Food refund ₹"
                                    + preview.refundAmount()
                                    + " requested. Additional charges ₹"
                                    + preview.retainedCharges()
                                    + " are retained. Provider confirmation is pending."
                            : "Order cancelled. No food payment remains to refund; additional"
                                    + " charges are retained.");
            return summary(order, manager);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    OrderCorrectionService.class,
                    "cancel(String,Cancellation,boolean)");
        }
    }

    /** Checks for unreconciled courier custody before releasing a delivery reservation. */
    private boolean hasOpenPartnerBooking(Order order) {
        final long started =
                MethodTiming.start(OrderCorrectionService.class, "hasOpenPartnerBooking(Order)");
        try {
            return order.getFulfillmentType() == FulfillmentType.DELIVERY
                    && Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS(SELECT 1 FROM delivery_partner_fallback WHERE"
                                            + " order_id=? AND state IN"
                                            + " ('UNCERTAIN','CONFIRMED','COLLECTED'))",
                                    Boolean.class,
                                    order.getId()));
        } finally {
            MethodTiming.finish(
                    started, OrderCorrectionService.class, "hasOpenPartnerBooking(Order)");
        }
    }

    /**
     * Checks whether a recorded branch timeout owns cancellation of this confirmed order.
     *
     * <p>Reads {@code paid_order_acceptance}. The cancellation command calls this under the order
     * lock used by timeout processing.
     *
     * @param order order being reviewed for cancellation
     * @return whether ordinary cancellation must leave the full refund to reconciliation
     */
    private boolean awaitingTimeoutRefund(Order order) {
        final long started =
                MethodTiming.start(OrderCorrectionService.class, "awaitingTimeoutRefund(Order)");
        try {
            return order.getOrderStatus() == OrderStatus.CONFIRMED
                    && Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS (SELECT 1 FROM paid_order_acceptance "
                                            + "WHERE order_id=? AND state='TIMED_OUT')",
                                    Boolean.class,
                                    order.getId()));
        } finally {
            MethodTiming.finish(
                    started, OrderCorrectionService.class, "awaitingTimeoutRefund(Order)");
        }
    }

    /**
     * Cancels an unfulfilled acceptance order and queues a full refund for its verified capture.
     *
     * <p>The acceptance decision and the caller's order lock must be in the same transaction.
     * Capacity release, inventory cancellation, refund state and customer notices commit together.
     *
     * @param order locked confirmed order
     * @param requestKey stable cancellation audit reference
     * @param reason audited operational reason
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void cancelUnaccepted(Order order, UUID requestKey, String reason) {
        final long started =
                MethodTiming.start(
                        OrderCorrectionService.class, "cancelUnaccepted(Order,UUID,String)");
        try {
            if (order.getOrderStatus() != OrderStatus.CONFIRMED
                    || !Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS(SELECT 1 FROM paid_order_acceptance WHERE"
                                            + " order_id=? AND state IN ('DECLINED','TIMED_OUT'))",
                                    Boolean.class,
                                    order.getId()))) {
                throw conflict("The order is not eligible for an acceptance refund.");
            }
            var captured = captured(order);
            if (captured.size() != 1
                    || captured.getFirst().getAmount().compareTo(order.getTotalAmount()) != 0) {
                throw conflict("Payment reconciliation is required before cancelling.");
            }
            var payment = captured.getFirst();
            jdbc.queryForList(
                    "SELECT id FROM payments WHERE id=? FOR UPDATE", Long.class, payment.getId());
            inventory.cancelOrderInventory(
                    order.getOrderNumber(), reason, "system:branch-acceptance");
            release(order);
            order.setOrderStatus(OrderStatus.CANCELLED);
            orders.saveAndFlush(order);
            payment.setRefundAmount(payment.getAmount());
            payment.setRefundReferenceId("GKC-" + UUID.randomUUID());
            payment.setRefundFailureReason(null);
            payment.setPaymentStatus(PaymentStatus.REFUND_PENDING);
            payments.saveAndFlush(payment);
            jdbc.update(
                    """
                    INSERT INTO order_corrections(order_id,request_key,kind,source_branch_id,
                        actor,reason,refund_amount,retained_charges)
                    VALUES (?,?,'CANCEL',?,'system:branch-acceptance',?,?,0)
                    """,
                    order.getId(),
                    requestKey,
                    order.getBranch().getId(),
                    reason,
                    payment.getAmount());
            loyalty.reconcile(order.getId());
            notifications.paymentChanged(payment.getId());
            notifications.orderReady(order.getId());
            notifications.correction(
                    order.getId(),
                    requestKey,
                    "Order cancelled",
                    "The branch could not accept your order. Reason: "
                            + reason
                            + ". A full refund was requested and is awaiting provider"
                            + " confirmation.");
        } finally {
            MethodTiming.finish(
                    started, OrderCorrectionService.class, "cancelUnaccepted(Order,UUID,String)");
        }
    }

    /**
     * Releases order correction data.
     *
     * @param order the order supplied to this method
     */
    private void release(Order order) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(OrderCorrectionService.class, "release(Order)");
        try {
            if (order.getFulfillmentType() == FulfillmentType.DELIVERY) {
                if (!delivery.release(order.getDeliveryHoldKey()))
                    throw conflict("The delivery reservation requires staff review.");
            } else {
                int changed =
                        order.getPickupType() == PickupType.NORMAL
                                ? slots.releaseNormalCapacity(order.getPickupSlot().getId())
                                : slots.releasePriorityCapacity(order.getPickupSlot().getId());
                if (changed != 1) throw conflict("Pickup capacity requires staff review.");
            }
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, OrderCorrectionService.class, "release(Order)");
        }
    }

    /**
     * Validates order correction data.
     *
     * @param key the key supplied to this method
     * @param reason the reason supplied to this method
     * @throws ResponseStatusException when the method rejects the request with {@code Choose a
     *     reason and a request key.}
     */
    private void validate(UUID key, String reason) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(OrderCorrectionService.class, "validate(UUID,String)");
        try {
            if (key == null || reason == null || reason.isBlank() || reason.trim().length() > 500)
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "Choose a reason and a request key.");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    OrderCorrectionService.class,
                    "validate(UUID,String)");
        }
    }

    /**
     * Creates an HTTP CONFLICT exception using the supplied rejection reason.
     *
     * @param text the text supplied to this method
     * @return the {@code ResponseStatusException} result
     */
    private ResponseStatusException conflict(String text) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(OrderCorrectionService.class, "conflict(String)");
        try {
            return new ResponseStatusException(HttpStatus.CONFLICT, text);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, OrderCorrectionService.class, "conflict(String)");
        }
    }

    /**
     * Immutable reschedule data contract.
     *
     * @param requestKey the request key
     * @param targetSlotId the target slot id
     * @param reason the reason
     */
    public record Reschedule(UUID requestKey, long targetSlotId, String reason) {}

    /**
     * Reschedules order correction data and returns the {@code Summary} result.
     *
     * @param number the number supplied to this method
     * @param input the input supplied to this method
     * @return the {@code Summary} result
     * @throws IllegalArgumentException when the method rejects the request with {@code Choose a
     *     pickup slot and reason.}
     * @throws org.springframework.security.access.AccessDeniedException when the method rejects the
     *     request with {@code Only admin or manager can change pickup timing.}
     */
    @Transactional
    public Summary reschedule(String number, Reschedule input) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(OrderCorrectionService.class, "reschedule(String,Reschedule)");
        try {
            var order = locked(number);
            if (!Set.of("OWNER_ADMIN", "MANAGER")
                    .contains(staff.getCurrentStaff().getRole().getName()))
                throw new org.springframework.security.access.AccessDeniedException(
                        "Only admin or manager can change pickup timing.");
            if (input == null)
                throw new IllegalArgumentException("Choose a pickup slot and reason.");
            return movePickup(
                    number,
                    new Transfer(
                            input.requestKey(),
                            order.getBranch().getId(),
                            input.targetSlotId(),
                            input.reason()),
                    true);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    OrderCorrectionService.class,
                    "reschedule(String,Reschedule)");
        }
    }

    /**
     * Transfers order correction data and returns the {@code Summary} result.
     *
     * @param number the number supplied to this method
     * @param input the input supplied to this method
     * @return the value of {@code movePickup(number, input, false)}
     */
    @Transactional
    public Summary transfer(String number, Transfer input) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(OrderCorrectionService.class, "transfer(String,Transfer)");
        try {
            return movePickup(number, input, false);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    OrderCorrectionService.class,
                    "transfer(String,Transfer)");
        }
    }

    /**
     * Moves pickup under the order lock. For an accepted cross-branch order, the transferring staff
     * member acknowledges the order at the receiving branch in the same transaction.
     *
     * @param number the number
     * @param input the input
     * @param reschedule the reschedule
     * @return the move pickup result
     */
    private Summary movePickup(String number, Transfer input, boolean reschedule) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        OrderCorrectionService.class, "movePickup(String,Transfer,boolean)");
        try {
            String kind = reschedule ? "RESCHEDULE" : "TRANSFER";
            var order = locked(number);
            staff.requirePermission(PermissionName.ORDER_CANCEL);
            staff.requirePermission(PermissionName.ORDER_VIEW);
            staff.requireBranchAccess(order.getBranch().getId());
            validate(
                    input == null ? null : input.requestKey(),
                    input == null ? null : input.reason());
            staff.requireBranchAccess(input.targetBranchId());
            var replay =
                    jdbc.queryForList(
                            "SELECT kind,target_branch_id,target_slot_id,reason FROM"
                                    + " order_corrections WHERE order_id=? AND request_key=?",
                            order.getId(),
                            input.requestKey());
            if (!replay.isEmpty()) {
                var row = replay.getFirst();
                if (!kind.equals(row.get("kind"))
                        || ((Number) row.get("target_branch_id")).longValue()
                                != input.targetBranchId()
                        || ((Number) row.get("target_slot_id")).longValue() != input.targetSlotId()
                        || !input.reason().trim().equals(row.get("reason")))
                    throw conflict("This request key was already used for another action.");
                return summary(order, true);
            }
            var acceptanceStates =
                    jdbc.queryForList(
                            "SELECT state FROM paid_order_acceptance WHERE order_id=?",
                            String.class,
                            order.getId());
            String acceptanceState =
                    acceptanceStates.isEmpty() ? null : acceptanceStates.getFirst();
            if (acceptanceState != null && !"ACCEPTED".equals(acceptanceState)) {
                throw conflict("Resolve branch acceptance before moving this order.");
            }
            boolean acknowledgeAtDestination = !reschedule && "ACCEPTED".equals(acceptanceState);
            if (acknowledgeAtDestination) {
                staff.requirePermission(PermissionName.ORDER_START_PREPARATION);
            }
            if (!summary(order, true).canTransfer()
                    || (!reschedule && order.getBranch().getId() == input.targetBranchId())
                    || Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS(SELECT 1 FROM kot WHERE order_id=?)",
                                    Boolean.class,
                                    order.getId())))
                throw conflict(
                        "Pickup can change only before preparation starts and before a KOT"
                                + " exists.");
            if (reschedule && order.getPickupSlot().getId() == input.targetSlotId())
                throw conflict("Choose a different pickup slot.");
            // Lock both parent policy rows in stable order to serialize closures and pricing
            // changes.
            jdbc.queryForList(
                    "SELECT id FROM branches WHERE id IN (?,?) ORDER BY id FOR SHARE",
                    Long.class,
                    order.getBranch().getId(),
                    input.targetBranchId());
            if (order.getRebate() != null
                    && order.getRebate().getBranch() != null
                    && order.getRebate().getBranch().getId() != input.targetBranchId())
                throw conflict(
                        "This offer belongs to the original branch. Cancel/refund and place a new"
                                + " order instead.");
            var items =
                    order.getItems().stream()
                            .map(
                                    i ->
                                            new com.gokulsweets.restaurant.order.dto
                                                    .CreateOrderItemRequest(
                                                    i.getProduct().getId(),
                                                    i.getQuantity(),
                                                    i.getWeightGrams()))
                            .toList();
            jdbc.queryForList(
                    "SELECT id FROM branch_products WHERE branch_id=? AND product_id IN (SELECT"
                        + " product_id FROM order_items WHERE order_id=?) ORDER BY id FOR SHARE",
                    Long.class,
                    input.targetBranchId(),
                    order.getId());
            jdbc.queryForList(
                    "SELECT id FROM products WHERE id IN (SELECT product_id FROM order_items WHERE"
                            + " order_id=?) ORDER BY id FOR SHARE",
                    Long.class,
                    order.getId());
            jdbc.queryForList(
                    "SELECT id FROM tax_categories WHERE id IN (SELECT p.tax_category_id FROM"
                        + " products p JOIN order_items i ON i.product_id=p.id WHERE i.order_id=?)"
                        + " ORDER BY id FOR SHARE",
                    Long.class,
                    order.getId());
            var target =
                    validation.validate(
                            new com.gokulsweets.restaurant.order.dto.CreateOrderRequest(
                                    input.targetBranchId(),
                                    input.targetSlotId(),
                                    order.getCustomerName(),
                                    order.getCustomerPhoneNormalized(),
                                    order.getPickupType(),
                                    items));
            var priced = calculation.calculate(target);
            if (priced.items().size() != order.getItems().size()
                    || priced.priorityCharge().compareTo(money(order.getPriorityCharge())) != 0
                    || priced.convenienceFee().compareTo(money(order.getConvenienceFee())) != 0
                    || priced.convenienceFeeTax().compareTo(money(order.getConvenienceFeeTax()))
                            != 0
                    || priced.convenienceFeeTaxRate()
                                    .compareTo(money(order.getConvenienceFeeTaxRate()))
                            != 0
                    || priced.paymentFeeRate().compareTo(money(order.getPaymentFeeRate())) != 0
                    || priced.paymentFeeTaxRate().compareTo(money(order.getPaymentFeeTaxRate()))
                            != 0)
                throw conflict(
                        "Branch charges differ. Cancel/refund and place a new order instead.");
            for (var line : priced.items()) {
                var old =
                        order.getItems().stream()
                                .filter(i -> i.getProduct().getId().equals(line.product().getId()))
                                .findFirst()
                                .orElseThrow();
                if (old.getUnitPrice().compareTo(line.unitPrice()) != 0
                        || old.getTaxRate().compareTo(line.taxRate()) != 0
                        || old.getTaxAmount().compareTo(line.taxAmount()) != 0
                        || old.getLineTotal().compareTo(line.lineTotal()) != 0)
                    throw conflict(
                            "Item prices or taxes differ. Cancel/refund and place a new order"
                                    + " instead.");
            }
            var oldBranch = order.getBranch().getId();
            long actorId = staff.getCurrentStaff().getId();
            String actor = "staff:" + actorId;
            int reserved =
                    order.getPickupType() == PickupType.NORMAL
                            ? slots.reserveNormalCapacity(input.targetSlotId())
                            : slots.reservePriorityCapacity(input.targetSlotId());
            if (reserved != 1) throw conflict("The receiving pickup slot is full.");
            boolean hadStock =
                    Boolean.TRUE.equals(
                            jdbc.queryForObject(
                                    "SELECT EXISTS(SELECT 1 FROM inventory_reservations WHERE"
                                            + " order_number=? AND status='CONFIRMED')",
                                    Boolean.class,
                                    order.getOrderNumber()));
            inventory.cancelOrderInventory(order.getOrderNumber(), input.reason(), actor);
            release(order);
            order.setBranch(target.branch());
            order.setPickupSlot(target.pickupSlot());
            reservations.reserveTransferredOrder(order, target, hadStock);
            inventory.confirmTransferredOrderInventory(order.getOrderNumber());
            orders.saveAndFlush(order);
            jdbc.update(
                    "INSERT INTO"
                        + " order_corrections(order_id,request_key,kind,source_branch_id,target_branch_id,target_slot_id,actor,reason)"
                        + " VALUES (?,?,?,?,?,?,?,?)",
                    order.getId(),
                    input.requestKey(),
                    kind,
                    oldBranch,
                    input.targetBranchId(),
                    input.targetSlotId(),
                    actor,
                    input.reason().trim());
            if (acknowledgeAtDestination) {
                // The linked correction keeps the original and receiving branches in the audit.
                jdbc.update(
                        """
UPDATE paid_order_acceptance SET branch_id=?,handler_id=?,decided_at=clock_timestamp()
WHERE order_id=?
""",
                        input.targetBranchId(),
                        actorId,
                        order.getId());
            }
            staffAlerts.pickupTransferred(order, input.requestKey());
            notifications.correction(
                    order.getId(),
                    input.requestKey(),
                    reschedule ? "Pickup time changed" : "Pickup branch changed",
                    "Collect this order only at "
                            + order.getBranch().getName()
                            + ". Your order number and pickup code stay the same. Check the updated"
                            + " pickup time in your order.");
            return summary(order, true);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    OrderCorrectionService.class,
                    "movePickup(String,Transfer,boolean)");
        }
    }
}
