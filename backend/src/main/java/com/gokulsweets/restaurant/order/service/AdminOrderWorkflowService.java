package com.gokulsweets.restaurant.order.service;

import com.gokulsweets.restaurant.kot.entity.Kot;
import com.gokulsweets.restaurant.kot.service.KotService;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.dto.admin.AdminOrderDetailResponse;
import com.gokulsweets.restaurant.order.entity.Order;
import com.gokulsweets.restaurant.order.enums.FulfillmentType;
import com.gokulsweets.restaurant.order.enums.OrderStatus;
import com.gokulsweets.restaurant.order.enums.PreparationBatchResult;
import com.gokulsweets.restaurant.order.repository.OrderRepository;
import com.gokulsweets.restaurant.security.StaffAuthorizationService;
import com.gokulsweets.restaurant.staff.PermissionName;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Coordinates admin order workflow operations. */
@Service
@RequiredArgsConstructor
@Slf4j
public class AdminOrderWorkflowService {

    private static final Map<OrderStatus, OrderStatus> ALLOWED_TRANSITIONS =
            Map.of(
                    OrderStatus.CONFIRMED,
                    OrderStatus.PREPARING,
                    OrderStatus.PREPARING,
                    OrderStatus.READY_FOR_PICKUP,
                    OrderStatus.READY_FOR_PICKUP,
                    OrderStatus.PICKED_UP);

    private static final Map<OrderStatus, OrderStatus> DELIVERY_TRANSITIONS =
            Map.of(
                    OrderStatus.CONFIRMED,
                    OrderStatus.PREPARING,
                    OrderStatus.PREPARING,
                    OrderStatus.READY_FOR_DELIVERY,
                    OrderStatus.READY_FOR_DELIVERY,
                    OrderStatus.OUT_FOR_DELIVERY,
                    OrderStatus.OUT_FOR_DELIVERY,
                    OrderStatus.DELIVERED);

    @org.springframework.beans.factory.annotation.Autowired
    private com.gokulsweets.restaurant.order.acceptance.OrderAcceptance orderAcceptance;

    private final OrderRepository orderRepository;

    private final AdminOrderQueryService adminOrderQueryService;

    private final StaffAuthorizationService staffAuthorizationService;

    private final KotService kotService;

    private final PreparationEligibilityService preparationEligibilityService;

    private final com.gokulsweets.restaurant.delivery.DeliveryDispatchPilotService dispatch;

    private final com.gokulsweets.restaurant.occasion.OccasionProductionReadinessService
            bulkReadiness;

    private final com.gokulsweets.restaurant.customer.notification.CustomerNotificationInbox
            notifications;

    private final PickupCodeService pickupCodes;

    private final com.gokulsweets.restaurant.loyalty.LoyaltyService loyalty;
    private final com.gokulsweets.restaurant.delivery.DeliveryCompletionEffects deliveryCompletion;

    /*
     * =========================================================
     * STANDARD SINGLE-ORDER STATUS TRANSITION
     * =========================================================
     */
    /**
     * Transitions status.
     *
     * @param orderNumber the order number
     * @param targetStatus the target status
     * @return the transition status result
     */
    @Transactional(noRollbackFor = PickupCodeRejectedException.class)
    public AdminOrderDetailResponse transitionStatus(String orderNumber, OrderStatus targetStatus) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        AdminOrderWorkflowService.class, "transitionStatus(String,OrderStatus)");
        try {
            return transitionStatus(orderNumber, targetStatus, null);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    AdminOrderWorkflowService.class,
                    "transitionStatus(String,OrderStatus)");
        }
    }

    /**
     * Transitions status.
     *
     * @param orderNumber the order number
     * @param targetStatus the target status
     * @param pickupCode the pickup code
     * @return the transition status result
     */
    @Transactional(noRollbackFor = PickupCodeRejectedException.class)
    public AdminOrderDetailResponse transitionStatus(
            String orderNumber, OrderStatus targetStatus, String pickupCode) {
        final long started =
                MethodTiming.start(
                        AdminOrderWorkflowService.class,
                        "transitionStatus(String,OrderStatus,String)");
        try {
            return transitionStatus(orderNumber, targetStatus, pickupCode, null, null, null);
        } finally {
            MethodTiming.finish(
                    started,
                    AdminOrderWorkflowService.class,
                    "transitionStatus(String,OrderStatus,String)");
        }
    }

    /** Applies a web order transition with a supervisor's verified code-free handover reason. */
    @Transactional(noRollbackFor = PickupCodeRejectedException.class)
    public AdminOrderDetailResponse transitionStatus(
            String orderNumber,
            OrderStatus targetStatus,
            String pickupCode,
            String handoverReason) {
        final long started =
                MethodTiming.start(
                        AdminOrderWorkflowService.class,
                        "transitionStatus(String,OrderStatus,String,String)");
        try {
            return transitionStatus(
                    orderNumber, targetStatus, pickupCode, null, handoverReason, null);
        } finally {
            MethodTiming.finish(
                    started,
                    AdminOrderWorkflowService.class,
                    "transitionStatus(String,OrderStatus,String,String)");
        }
    }

    /** Applies a web transition against the kitchen attempt shown on the operator's screen. */
    @Transactional(noRollbackFor = PickupCodeRejectedException.class)
    public AdminOrderDetailResponse transitionStatus(
            String orderNumber,
            OrderStatus targetStatus,
            String pickupCode,
            String handoverReason,
            Long preparationAuditId) {
        final long started =
                MethodTiming.start(
                        AdminOrderWorkflowService.class,
                        "transitionStatus(String,OrderStatus,String,String,Long)");
        try {
            return transitionStatus(
                    orderNumber,
                    targetStatus,
                    pickupCode,
                    null,
                    handoverReason,
                    preparationAuditId);
        } finally {
            MethodTiming.finish(
                    started,
                    AdminOrderWorkflowService.class,
                    "transitionStatus(String,OrderStatus,String,String,Long)");
        }
    }

    /** Called only by the locked whole-trip pickup transaction. */
    @Transactional
    public AdminOrderDetailResponse transitionGroupedDispatch(String orderNumber, UUID tripId) {
        final long started =
                MethodTiming.start(
                        AdminOrderWorkflowService.class, "transitionGroupedDispatch(String,UUID)");
        try {
            return transitionStatus(
                    orderNumber, OrderStatus.OUT_FOR_DELIVERY, null, tripId, null, null);
        } finally {
            MethodTiming.finish(
                    started,
                    AdminOrderWorkflowService.class,
                    "transitionGroupedDispatch(String,UUID)");
        }
    }

    /**
     * Applies the same custody effects as a web dispatch for an order already locked and verified
     * as part of the device pickup transaction. The device's branch is checked again here.
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
    public void transitionDeviceGroupedDispatch(long orderId, long branchId, UUID tripId) {
        final long started =
                MethodTiming.start(
                        AdminOrderWorkflowService.class,
                        "transitionDeviceGroupedDispatch(long,long,UUID)");
        try {
            var order = orderRepository.findById(orderId).orElseThrow();
            if (order.getBranch().getId() != branchId
                    || order.getFulfillmentType() != FulfillmentType.DELIVERY)
                throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            dispatch.requireAssignment(orderId, tripId);
            if (orderRepository.transitionStatus(
                            orderId, OrderStatus.READY_FOR_DELIVERY, OrderStatus.OUT_FOR_DELIVERY)
                    != 1)
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT, "The order is no longer ready.");
            notifications.orderReady(orderId);
            dispatch.recordTransition(orderId, "DISPATCHED");
        } finally {
            MethodTiming.finish(
                    started,
                    AdminOrderWorkflowService.class,
                    "transitionDeviceGroupedDispatch(long,long,UUID)");
        }
    }

    /** Applies one transition with an optional explicitly scoped grouped dispatch. */
    private AdminOrderDetailResponse transitionStatus(
            String orderNumber,
            OrderStatus targetStatus,
            String pickupCode,
            UUID tripId,
            String handoverReason,
            Long preparationAuditId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        AdminOrderWorkflowService.class,
                        "transitionStatus(String,OrderStatus,String,UUID,String,Long)");
        try {
            Order order =
                    orderRepository
                            .findForUpdate(orderNumber)
                            .orElseThrow(
                                    () -> {
                                        log.warn(
                                                "Admin status transition failed because order does"
                                                        + " not exist: orderNumber={}",
                                                orderNumber);
                                        return new IllegalArgumentException(
                                                "Order does not exist.");
                                    });
            staffAuthorizationService.requireBranchAccess(order.getBranch().getId());
            OrderStatus currentStatus = order.getOrderStatus();
            /*
             * =====================================================
             * IDEMPOTENT DUPLICATE REQUEST
             * =====================================================
             */
            if (currentStatus == targetStatus) {
                if (targetStatus == OrderStatus.PICKED_UP)
                    staffAuthorizationService.requirePermission(
                            PermissionName.ORDER_MARK_PICKED_UP);
                log.debug(
                        "Ignoring duplicate admin order transition: orderNumber={}, status={}",
                        orderNumber,
                        currentStatus);
                return adminOrderQueryService.getOrder(orderNumber);
            }
            /*
             * =====================================================
             * BUSINESS WORKFLOW VALIDATION
             * =====================================================
             */
            OrderStatus allowedTarget =
                    (order.getFulfillmentType() == FulfillmentType.DELIVERY
                                    ? DELIVERY_TRANSITIONS
                                    : ALLOWED_TRANSITIONS)
                            .get(currentStatus);
            if (allowedTarget == null || allowedTarget != targetStatus) {
                log.warn(
                        "Invalid admin order transition: orderNumber={}, currentStatus={},"
                                + " requestedStatus={}",
                        orderNumber,
                        currentStatus,
                        targetStatus);
                throw new IllegalStateException(
                        "Order cannot move from " + currentStatus + " to " + targetStatus + ".");
            }
            /*
             * =====================================================
             * TRANSITION-SPECIFIC PERMISSION
             * =====================================================
             */
            requirePermissionForTransition(order.getFulfillmentType(), currentStatus, targetStatus);
            if (targetStatus == OrderStatus.READY_FOR_DELIVERY
                    && !Objects.equals(preparationAuditId, order.getDeliveryPreparationAuditId())) {
                throw new ResponseStatusException(
                        HttpStatus.CONFLICT,
                        "Preparation changed. Refresh the order and verify the current parcel.");
            }
            if (targetStatus == OrderStatus.PICKED_UP)
                pickupCodes.verifyAndConsume(order, pickupCode);
            if (targetStatus == OrderStatus.READY_FOR_PICKUP)
                bulkReadiness.requireReady(order.getId());
            if (order.getFulfillmentType() == FulfillmentType.DELIVERY
                    && targetStatus == OrderStatus.OUT_FOR_DELIVERY) {
                if (tripId == null) {
                    dispatch.requireAssignment(order.getId());
                    dispatch.recordSupervisorHandover(order.getId(), false, handoverReason);
                } else {
                    dispatch.requireAssignment(order.getId(), tripId);
                }
            }
            /*
             * =====================================================
             * PREPARATION ELIGIBILITY
             * =====================================================
             *
             * This closes the manual/detail-screen bypass.
             *
             * A CONFIRMED future order may not be moved to
             * PREPARING until its preparation window opens.
             */
            if (isStartPreparationTransition(currentStatus, targetStatus)) {
                requirePreparationEligibility(order);
            }
            /*
             * =====================================================
             * ATOMIC ORDER STATUS TRANSITION
             * =====================================================
             */
            if (targetStatus == OrderStatus.DELIVERED)
                dispatch.requireSupervisorDeliveryOverride(order.getId(), handoverReason);
            int updatedRows =
                    orderRepository.transitionStatus(order.getId(), currentStatus, targetStatus);
            /*
             * =====================================================
             * CONCURRENT UPDATE
             * =====================================================
             */
            if (updatedRows == 1) {
                if (targetStatus == OrderStatus.DELIVERED) {
                    deliveryCompletion.finish(
                            order.getId(),
                            orderNumber,
                            "STAFF:" + staffAuthorizationService.getCurrentStaff().getId());
                } else {
                    if (targetStatus == OrderStatus.PICKED_UP) loyalty.reconcile(order.getId());
                    notifications.orderReady(order.getId());
                    if (targetStatus == OrderStatus.OUT_FOR_DELIVERY)
                        dispatch.recordTransition(order.getId(), "DISPATCHED");
                }
            }
            if (updatedRows == 0) {
                Order latest = orderRepository.findById(order.getId()).orElseThrow();
                if (latest.getOrderStatus() == targetStatus) {
                    log.debug(
                            "Order transition already completed by another request: orderNumber={},"
                                    + " status={}",
                            orderNumber,
                            targetStatus);
                    return adminOrderQueryService.getOrder(orderNumber);
                }
                log.warn(
                        "Order status changed concurrently: orderNumber={}, expectedStatus={},"
                                + " currentStatus={}",
                        orderNumber,
                        currentStatus,
                        latest.getOrderStatus());
                throw new IllegalStateException(
                        "Order status changed while the request was being processed. Please refresh"
                                + " and try again.");
            }
            /*
             * =====================================================
             * PREPARATION SIDE EFFECT: CREATE KOT
             * =====================================================
             */
            if (isStartPreparationTransition(currentStatus, targetStatus)) {
                createPreparationKot(order.getId(), orderNumber);
            }
            log.info(
                    "Admin order status transitioned: orderNumber={}, from={}, to={}",
                    orderNumber,
                    currentStatus,
                    targetStatus);
            return adminOrderQueryService.getOrder(orderNumber);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    AdminOrderWorkflowService.class,
                    "transitionStatus(String,OrderStatus,String,UUID,String,Long)");
        }
    }

    /*
     * =========================================================
     * STRICT BATCH START PREPARATION
     * =========================================================
     *
     * Unlike the general transition method, this returns an
     * explicit operational result so batch processing can
     * distinguish:
     *
     * - this request actually started preparation
     * - another staff member already started it
     * - it is no longer eligible
     * - its status changed
     *
     * Each invocation runs in its own transaction because the
     * batch coordinator itself will NOT have a transaction.
     */
    /**
     * Starts preparation for batch.
     *
     * @param orderNumber the order number
     * @param expectedBranchId the expected branch id
     * @return the start preparation for batch result
     */
    @Transactional
    public PreparationBatchResult startPreparationForBatch(
            String orderNumber, Long expectedBranchId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        AdminOrderWorkflowService.class, "startPreparationForBatch(String,Long)");
        try {
            if (orderNumber == null || orderNumber.isBlank()) {
                return PreparationBatchResult.NOT_FOUND;
            }
            Order order = orderRepository.findByOrderNumber(orderNumber.trim()).orElse(null);
            if (order == null) {
                return PreparationBatchResult.NOT_FOUND;
            }
            Long actualBranchId = order.getBranch().getId();
            staffAuthorizationService.requireBranchAccess(actualBranchId);
            staffAuthorizationService.requirePermission(PermissionName.ORDER_START_PREPARATION);
            if (expectedBranchId == null || !actualBranchId.equals(expectedBranchId)) {
                return PreparationBatchResult.BRANCH_MISMATCH;
            }
            OrderStatus currentStatus = order.getOrderStatus();
            if (currentStatus == OrderStatus.PREPARING) {
                return PreparationBatchResult.ALREADY_PREPARING;
            }
            if (currentStatus != OrderStatus.CONFIRMED) {
                return PreparationBatchResult.STATUS_CHANGED;
            }
            if (orderAcceptance != null && !orderAcceptance.allowsPreparation(order.getId())) {
                return PreparationBatchResult.NOT_ELIGIBLE;
            }
            PreparationEligibility eligibility = preparationEligibilityService.evaluate(order);
            if (!eligibility.canStartPreparation()) {
                log.debug(
                        "Batch preparation skipped because order is not eligible: orderNumber={},"
                                + " preparationStatus={}, eligibleAt={}",
                        orderNumber,
                        eligibility.status(),
                        eligibility.eligibleAt());
                return PreparationBatchResult.NOT_ELIGIBLE;
            }
            int updatedRows =
                    orderRepository.transitionStatus(
                            order.getId(), OrderStatus.CONFIRMED, OrderStatus.PREPARING);
            /*
             * Another terminal may have won between our read and
             * atomic update.
             */
            if (updatedRows == 0) {
                Order latest = orderRepository.findById(order.getId()).orElse(null);
                if (latest == null) {
                    return PreparationBatchResult.NOT_FOUND;
                }
                if (latest.getOrderStatus() == OrderStatus.PREPARING) {
                    return PreparationBatchResult.ALREADY_PREPARING;
                }
                return PreparationBatchResult.STATUS_CHANGED;
            }
            notifications.orderReady(order.getId());
            createPreparationKot(order.getId(), orderNumber);
            log.info(
                    "Batch preparation started successfully: orderId={}, orderNumber={},"
                            + " branchId={}",
                    order.getId(),
                    orderNumber,
                    actualBranchId);
            return PreparationBatchResult.STARTED;
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    AdminOrderWorkflowService.class,
                    "startPreparationForBatch(String,Long)");
        }
    }

    /*
     * =========================================================
     * PREPARATION ELIGIBILITY
     * =========================================================
     */
    /**
     * Requires preparation eligibility.
     *
     * @param order the order
     */
    private void requirePreparationEligibility(Order order) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        AdminOrderWorkflowService.class, "requirePreparationEligibility(Order)");
        try {
            if (orderAcceptance != null && !orderAcceptance.allowsPreparation(order.getId())) {
                throw new IllegalStateException(
                        "Accept this paid order before starting preparation.");
            }
            PreparationEligibility eligibility = preparationEligibilityService.evaluate(order);
            if (eligibility.canStartPreparation()) {
                return;
            }
            log.warn(
                    "Start preparation rejected because preparation window has not opened:"
                            + " orderId={}, orderNumber={}, preparationStatus={}, eligibleAt={},"
                            + " pickupAt={}",
                    order.getId(),
                    order.getOrderNumber(),
                    eligibility.status(),
                    eligibility.eligibleAt(),
                    eligibility.pickupAt());
            throw new IllegalStateException(
                    "Order is not yet eligible for preparation. Preparation becomes available at "
                            + eligibility.eligibleAt()
                            + ".");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    AdminOrderWorkflowService.class,
                    "requirePreparationEligibility(Order)");
        }
    }

    /*
     * =========================================================
     * PREPARATION KOT
     * =========================================================
     */
    /**
     * Creates preparation kot.
     *
     * @param orderId the order id
     * @param orderNumber the order number
     * @return the create preparation kot result
     */
    private Kot createPreparationKot(Long orderId, String orderNumber) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        AdminOrderWorkflowService.class, "createPreparationKot(Long,String)");
        try {
            Order preparingOrder =
                    orderRepository
                            .findDetailedByOrderNumber(orderNumber)
                            .orElseThrow(
                                    () -> {
                                        log.error(
                                                "Order disappeared after successful PREPARING"
                                                        + " transition: orderId={}, orderNumber={}",
                                                orderId,
                                                orderNumber);
                                        return new IllegalStateException(
                                                "Order could not be reloaded after starting"
                                                        + " preparation.");
                                    });
            Kot kot = kotService.getOrCreateForPreparation(preparingOrder);
            log.info(
                    "Preparation KOT linked to order: orderId={}, orderNumber={}, kotId={},"
                            + " kotNumber={}, startedByStaffId={}, startedByStaffName={}",
                    preparingOrder.getId(),
                    preparingOrder.getOrderNumber(),
                    kot.getId(),
                    kot.getKotNumber(),
                    kot.getStartedByStaffId(),
                    kot.getStartedByStaffName());
            return kot;
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    AdminOrderWorkflowService.class,
                    "createPreparationKot(Long,String)");
        }
    }

    /*
     * =========================================================
     * START PREPARATION TRANSITION
     * =========================================================
     */
    /**
     * Reports whether start preparation transition.
     *
     * @param currentStatus the current status
     * @param targetStatus the target status
     * @return the is start preparation transition result
     */
    private boolean isStartPreparationTransition(
            OrderStatus currentStatus, OrderStatus targetStatus) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        AdminOrderWorkflowService.class,
                        "isStartPreparationTransition(OrderStatus,OrderStatus)");
        try {
            return currentStatus == OrderStatus.CONFIRMED && targetStatus == OrderStatus.PREPARING;
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    AdminOrderWorkflowService.class,
                    "isStartPreparationTransition(OrderStatus,OrderStatus)");
        }
    }

    /*
     * =========================================================
     * TRANSITION PERMISSIONS
     * =========================================================
     */
    /**
     * Requires permission for transition.
     *
     * @param fulfillmentType the fulfillment type
     * @param currentStatus the current status
     * @param targetStatus the target status
     */
    private void requirePermissionForTransition(
            FulfillmentType fulfillmentType, OrderStatus currentStatus, OrderStatus targetStatus) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        AdminOrderWorkflowService.class,
                        "requirePermissionForTransition(FulfillmentType,OrderStatus,OrderStatus)");
        try {
            if (currentStatus == OrderStatus.CONFIRMED && targetStatus == OrderStatus.PREPARING) {
                staffAuthorizationService.requirePermission(PermissionName.ORDER_START_PREPARATION);
                return;
            }
            if (currentStatus == OrderStatus.PREPARING
                    && (targetStatus == OrderStatus.READY_FOR_PICKUP
                            || targetStatus == OrderStatus.READY_FOR_DELIVERY)) {
                staffAuthorizationService.requirePermission(PermissionName.ORDER_MARK_READY);
                return;
            }
            if (fulfillmentType == FulfillmentType.DELIVERY
                    && currentStatus == OrderStatus.READY_FOR_DELIVERY
                    && targetStatus == OrderStatus.OUT_FOR_DELIVERY) {
                staffAuthorizationService.requirePermission(PermissionName.ORDER_DISPATCH_DELIVERY);
                return;
            }
            if (fulfillmentType == FulfillmentType.DELIVERY
                    && currentStatus == OrderStatus.OUT_FOR_DELIVERY
                    && targetStatus == OrderStatus.DELIVERED) {
                staffAuthorizationService.requirePermission(PermissionName.ORDER_CONFIRM_DELIVERY);
                return;
            }
            if (currentStatus == OrderStatus.READY_FOR_PICKUP
                    && targetStatus == OrderStatus.PICKED_UP) {
                staffAuthorizationService.requirePermission(PermissionName.ORDER_MARK_PICKED_UP);
                return;
            }
            throw new AccessDeniedException(
                    "You do not have permission to perform this transition.");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    AdminOrderWorkflowService.class,
                    "requirePermissionForTransition(FulfillmentType,OrderStatus,OrderStatus)");
        }
    }
}
