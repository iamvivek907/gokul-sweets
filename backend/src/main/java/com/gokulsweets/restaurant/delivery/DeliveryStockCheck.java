package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.inventory.config.InventoryProperties;
import com.gokulsweets.restaurant.inventory.entity.BranchInventoryPolicy;
import com.gokulsweets.restaurant.inventory.entity.InventoryDailyAllocation;
import com.gokulsweets.restaurant.inventory.enums.InventoryControlMode;
import com.gokulsweets.restaurant.inventory.enums.InventoryUnit;
import com.gokulsweets.restaurant.inventory.repository.BranchInventoryPolicyRepository;
import com.gokulsweets.restaurant.inventory.repository.InventoryDailyAllocationRepository;
import com.gokulsweets.restaurant.inventory.service.InventoryAvailabilityService;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.dto.CreateOrderItemRequest;
import com.gokulsweets.restaurant.order.service.OrderValidationService;
import com.gokulsweets.restaurant.order.service.model.ValidatedOrderItem;
import com.gokulsweets.restaurant.order.service.model.ValidatedPickupCart;
import com.gokulsweets.restaurant.product.ProductSaleMode;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Backend delivery stock check contract and implementation. */
@Service
@RequiredArgsConstructor
public class DeliveryStockCheck {

    private final InventoryProperties inventory;

    private final OrderValidationService validation;

    private final BranchInventoryPolicyRepository policies;

    private final InventoryDailyAllocationRepository allocations;

    private final InventoryAvailabilityService availability;

    private final Clock inventoryClock;

    /**
     * Returns check information for delivery stock check.
     *
     * @param branchId the branch id supplied to this method
     * @param date the date supplied to this method
     * @param requested the requested supplied to this method
     * @return the value of {@code check(branchId, date, requested, null)}
     */
    @Transactional(readOnly = true)
    public Check check(long branchId, LocalDate date, List<CreateOrderItemRequest> requested) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryStockCheck.class,
                        "check(long,LocalDate,List<CreateOrderItemRequest>)");
        try {
            return check(branchId, date, requested, null);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryStockCheck.class,
                    "check(long,LocalDate,List<CreateOrderItemRequest>)");
        }
    }

    /**
     * A future rider window must fit every line's approved plan and preparation cutoff.
     *
     * @param branchId the branch id
     * @param date the date
     * @param startsAt the starts at
     * @param requested the requested
     * @return the operation result
     */
    @Transactional(readOnly = true)
    public Check checkWindow(
            long branchId,
            LocalDate date,
            LocalTime startsAt,
            List<CreateOrderItemRequest> requested) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryStockCheck.class,
                        "checkWindow(long,LocalDate,LocalTime,List<CreateOrderItemRequest>)");
        try {
            if (startsAt == null) return new Check(false, "Choose a delivery window.");
            return check(branchId, date, requested, startsAt);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryStockCheck.class,
                    "checkWindow(long,LocalDate,LocalTime,List<CreateOrderItemRequest>)");
        }
    }

    /**
     * Checks the entire promised delivery interval against branch product service rules.
     *
     * @param branchId the branch id
     * @param date the service date
     * @param startsAt start of the delivery window
     * @param endsAt end of the delivery window
     * @param requested requested items
     * @param future whether future stock validation is handled separately
     * @return whether this window must not be offered
     */
    @Transactional(readOnly = true)
    public boolean windowUnavailable(
            long branchId,
            LocalDate date,
            LocalTime startsAt,
            LocalTime endsAt,
            List<CreateOrderItemRequest> requested,
            boolean future) {
        long started =
                MethodTiming.start(
                        DeliveryStockCheck.class,
                        "windowUnavailable(long,LocalDate,LocalTime,LocalTime,List<CreateOrderItemRequest>,boolean)");
        try {
            if (startsAt == null || endsAt == null || !endsAt.isAfter(startsAt)) return true;
            var cart = validation.validatePickupCartWithWindows(branchId, requested);
            if (!fitsServiceWindow(cart, date, startsAt, endsAt, requested)) return true;
            return !future && !checkWindow(branchId, date, startsAt, requested).available();
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryStockCheck.class,
                    "windowUnavailable(long,LocalDate,LocalTime,LocalTime,List<CreateOrderItemRequest>,boolean)");
        }
    }

    /**
     * Returns check information for delivery stock check.
     *
     * @param branchId the branch id supplied to this method
     * @param date the date supplied to this method
     * @param requested the requested supplied to this method
     * @param startsAt the starts at supplied to this method
     * @return the {@code Check} result
     */
    private Check check(
            long branchId,
            LocalDate date,
            List<CreateOrderItemRequest> requested,
            LocalTime startsAt) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryStockCheck.class,
                        "check(long,LocalDate,List<CreateOrderItemRequest>,LocalTime)");
        try {
            if (requested == null || requested.isEmpty() || requested.size() > 50)
                return new Check(false, "Add between 1 and 50 valid cart items.");
            if (!inventory.isEnforcementEnabled())
                return new Check(false, "Daily stock verification is not enabled.");
            var snapshot = snapshot(date, validation.validatePickupCart(branchId, requested));
            if (!snapshot.daily().available() || startsAt == null) return snapshot.daily();
            return !snapshot.futurePlanMissingIds().isEmpty()
                            || date.atTime(startsAt).isBefore(snapshot.earliest())
                    ? new Check(
                            false,
                            "Production is not approved and ready before this delivery window.")
                    : snapshot.daily();
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryStockCheck.class,
                    "check(long,LocalDate,List<CreateOrderItemRequest>,LocalTime)");
        }
    }

    /** Loads stock and product service rules once per quote, never across requests. */
    @Transactional(readOnly = true)
    public QuoteStock forQuote(
            long branchId,
            LocalDate date,
            List<CreateOrderItemRequest> requested,
            long travelSeconds) {
        long started =
                MethodTiming.start(
                        DeliveryStockCheck.class,
                        "forQuote(long,LocalDate,List<CreateOrderItemRequest>,long)");
        try {
            if (requested == null || requested.isEmpty() || requested.size() > 50)
                return new QuoteStock(
                        new Check(false, "Add between 1 and 50 valid cart items."),
                        (start, end) -> false);
            if (!inventory.isEnforcementEnabled())
                return new QuoteStock(
                        new Check(false, "Daily stock verification is not enabled."),
                        (start, end) -> false);
            var cart = validation.validatePickupCartWithWindows(branchId, requested);
            var snapshot = snapshot(date, cart.items());
            if (snapshot.daily().available() && !snapshot.futurePlanMissingIds().isEmpty())
                return new QuoteStock(
                        new Check(
                                false,
                                "Some items are not scheduled for future delivery yet. Choose"
                                        + " today or review your cart.",
                                snapshot.futurePlanMissingIds()),
                        (start, end) -> false);
            var requestItems = List.copyOf(requested);
            var earliestArrival = snapshot.earliest().plusSeconds(Math.max(0, travelSeconds));
            return new QuoteStock(
                    snapshot.daily(),
                    (start, end) ->
                            snapshot.daily().available()
                                    && snapshot.futurePlanMissingIds().isEmpty()
                                    && start != null
                                    && end != null
                                    && end.isAfter(start)
                                    && !date.atTime(start).isBefore(snapshot.earliest())
                                    && !date.atTime(end).isBefore(earliestArrival)
                                    && fitsServiceWindow(cart, date, start, end, requestItems),
                    earliestArrival,
                    snapshot.productionLeadSeconds(),
                    (from, until) -> serviceIntervals(cart, from, until, requestItems));
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryStockCheck.class,
                    "forQuote(long,LocalDate,List<CreateOrderItemRequest>,long)");
        }
    }

    /** Walks actual rule transitions rather than rejecting an entire coarse rider window. */
    private List<DeliveryTiming.Interval> serviceIntervals(
            ValidatedPickupCart cart,
            LocalDateTime from,
            LocalDateTime until,
            List<CreateOrderItemRequest> requested) {
        long started =
                MethodTiming.start(
                        DeliveryStockCheck.class,
                        "serviceIntervals(ValidatedPickupCart,LocalDateTime,LocalDateTime,List<CreateOrderItemRequest>)");
        try {
            var intervals = new java.util.ArrayList<DeliveryTiming.Interval>();
            var cursor = from;
            var zone = ZoneId.of("Asia/Kolkata");
            // A quote is confined to a single service day; fail closed if rules are pathological.
            for (int steps = 0; cursor.isBefore(until) && steps < 256; steps++) {
                var state = cart.serviceAt().apply(cursor);
                var next = until;
                boolean availableNow = true;
                if (state.enabled()) {
                    for (var item : requested) {
                        var status = state.status(item.productId());
                        if (status == null) return List.of();
                        availableNow &= status.available();
                        if (status.nextChangeAt() != null) {
                            var change = LocalDateTime.ofInstant(status.nextChangeAt(), zone);
                            if (change.isAfter(cursor) && change.isBefore(next)) next = change;
                        }
                    }
                }
                if (availableNow) {
                    if (!intervals.isEmpty() && intervals.getLast().end().equals(cursor)) {
                        var previous = intervals.removeLast();
                        intervals.add(new DeliveryTiming.Interval(previous.start(), next));
                    } else {
                        intervals.add(new DeliveryTiming.Interval(cursor, next));
                    }
                }
                cursor = next;
            }
            return cursor.isBefore(until) ? List.of() : List.copyOf(intervals);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryStockCheck.class,
                    "serviceIntervals(ValidatedPickupCart,LocalDateTime,LocalDateTime,List<CreateOrderItemRequest>)");
        }
    }

    /** Rejects intervals that cross any product service-rule cutoff. */
    private boolean fitsServiceWindow(
            ValidatedPickupCart cart,
            LocalDate date,
            LocalTime startsAt,
            LocalTime endsAt,
            List<CreateOrderItemRequest> requested) {
        long started =
                MethodTiming.start(
                        DeliveryStockCheck.class,
                        "fitsServiceWindow(ValidatedPickupCart,LocalDate,LocalTime,LocalTime,List<CreateOrderItemRequest>)");
        try {
            var start = cart.serviceAt().apply(date.atTime(startsAt));
            var end = cart.serviceAt().apply(date.atTime(endsAt).minusNanos(1));
            var endInstant = date.atTime(endsAt).atZone(ZoneId.of("Asia/Kolkata")).toInstant();
            if (start.enabled()) {
                for (var item : requested) {
                    var first = start.status(item.productId());
                    var last = end.status(item.productId());
                    if (first == null || last == null || !first.available() || !last.available())
                        return false;
                    if (first.nextChangeAt() != null && first.nextChangeAt().isBefore(endInstant))
                        return false;
                }
            }
            return true;
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryStockCheck.class,
                    "fitsServiceWindow(ValidatedPickupCart,LocalDate,LocalTime,LocalTime,List<CreateOrderItemRequest>)");
        }
    }

    /** Reads each allocation and policy once and derives the latest required ready time. */
    private StockSnapshot snapshot(LocalDate date, List<ValidatedOrderItem> items) {
        long started =
                MethodTiming.start(
                        DeliveryStockCheck.class, "snapshot(LocalDate,List<ValidatedOrderItem>)");
        try {
            var ids = items.stream().map(item -> item.branchProduct().getId()).toList();
            Map<Long, BranchInventoryPolicy> byId =
                    policies.findByBranchProductIdIn(ids).stream()
                            .collect(
                                    Collectors.toMap(
                                            p -> p.getBranchProduct().getId(),
                                            Function.identity()));
            Map<Long, InventoryDailyAllocation> daily =
                    allocations.findByBranchProductIdInAndServiceDate(ids, date).stream()
                            .collect(
                                    Collectors.toMap(
                                            a -> a.getBranchProduct().getId(),
                                            Function.identity()));
            LocalDateTime now = LocalDateTime.now(inventoryClock);
            LocalDate today = now.toLocalDate();
            LocalDateTime earliest = LocalDateTime.MIN;
            var futurePlanMissingIds = new java.util.ArrayList<Long>();
            long productionLeadSeconds = 0;
            var unavailableProducts = new java.util.ArrayList<Long>();
            for (var item : items) {
                var id = item.branchProduct().getId();
                var policy = byId.get(id);
                var allocation = daily.get(id);
                InventoryUnit unit =
                        item.saleMode() == ProductSaleMode.WEIGHT
                                ? InventoryUnit.GRAM
                                : InventoryUnit.PIECE;
                BigDecimal quantity =
                        BigDecimal.valueOf(
                                item.saleMode() == ProductSaleMode.WEIGHT
                                        ? item.weightGrams()
                                        : item.quantity());
                if (policy == null
                        || allocation == null
                        || !policy.isOnlineEnabled()
                        || policy.getControlMode() == InventoryControlMode.SLOT_CAPACITY
                        || policy.getInventoryUnit() != unit
                        || allocation.getInventoryUnit() != unit
                        || date.isAfter(today.plusDays(policy.getBookingHorizonDays()))) {
                    unavailableProducts.add(item.product().getId());
                    continue;
                }
                var available = availability.calculate(allocation, policy);
                if (!available.orderable()
                        || available.availableQuantity().compareTo(quantity) < 0) {
                    unavailableProducts.add(item.product().getId());
                    continue;
                }
                if (date.isAfter(today)
                        && (policy.getControlMode() != InventoryControlMode.DAILY_PRODUCTION
                                || allocation.getExpectedReadyAt() == null))
                    futurePlanMissingIds.add(item.product().getId());
                productionLeadSeconds =
                        Math.max(productionLeadSeconds, policy.getProductionLeadMinutes() * 60L);
                var readyAt = now.plusMinutes(policy.getProductionLeadMinutes());
                if (allocation.getExpectedReadyAt() != null
                        && allocation.getExpectedReadyAt().isAfter(readyAt))
                    readyAt = allocation.getExpectedReadyAt();
                if (readyAt.isAfter(earliest)) earliest = readyAt;
            }
            if (!unavailableProducts.isEmpty()) {
                unavailableProducts.addAll(futurePlanMissingIds);
                return new StockSnapshot(
                        new Check(
                                false,
                                "Some cart items do not have enough approved stock for this date.",
                                List.copyOf(unavailableProducts)),
                        earliest,
                        List.copyOf(futurePlanMissingIds),
                        productionLeadSeconds);
            }
            return new StockSnapshot(
                    new Check(true, null),
                    earliest,
                    List.copyOf(futurePlanMissingIds),
                    productionLeadSeconds);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryStockCheck.class,
                    "snapshot(LocalDate,List<ValidatedOrderItem>)");
        }
    }

    /** Daily stock decision, latest production-ready time and future-plan completeness. */
    private record StockSnapshot(
            Check daily,
            LocalDateTime earliest,
            List<Long> futurePlanMissingIds,
            long productionLeadSeconds) {}

    /** Immutable request-local stock decision and interval evaluator. */
    public record QuoteStock(
            Check daily,
            BiPredicate<LocalTime, LocalTime> windowAvailable,
            LocalDateTime earliestArrival,
            long productionLeadSeconds,
            BiFunction<LocalDateTime, LocalDateTime, List<DeliveryTiming.Interval>>
                    serviceIntervals) {
        public QuoteStock(
                Check daily,
                BiPredicate<LocalTime, LocalTime> windowAvailable,
                LocalDateTime earliestArrival) {
            this(daily, windowAvailable, earliestArrival, 0, null);
        }

        public QuoteStock(Check daily, BiPredicate<LocalTime, LocalTime> windowAvailable) {
            this(daily, windowAvailable, null);
        }
    }

    /**
     * Immutable check data contract.
     *
     * @param available the available
     * @param reason why the cart cannot be offered
     * @param unavailableProductIds catalog IDs affected by the stock check
     */
    public record Check(boolean available, String reason, List<Long> unavailableProductIds) {
        /**
         * Represents a stock result without product-specific failures.
         *
         * @param available whether stock supports the request
         * @param reason optional reason for rejection
         */
        public Check(boolean available, String reason) {
            this(available, reason, List.of());
        }
    }
}
