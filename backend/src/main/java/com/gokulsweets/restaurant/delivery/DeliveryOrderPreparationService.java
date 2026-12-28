package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.branch.BranchRepository;
import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.delivery.topology.ZoneLookupService;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.service.OrderCalculationService;
import com.gokulsweets.restaurant.order.service.OrderValidationService;
import com.gokulsweets.restaurant.order.service.model.OrderCalculationResult;
import com.gokulsweets.restaurant.order.service.model.ValidatedOrderData;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/** Internal, provisional price and eligibility check for a selected delivery window. */
@Service
@RequiredArgsConstructor
public class DeliveryOrderPreparationService {

    private final EnhancementProperties flags;

    private final DeliveryCapacityService capacity;

    private final BranchRepository branches;

    private final OrderValidationService validation;

    private final OrderCalculationService calculation;

    private final DeliveryEconomicsService economics;

    /**
     * Prepares delivery order preparation data and returns the {@code Prepared} result.
     *
     * @param request the request supplied to this method
     * @param windowId the window id supplied to this method
     * @return the {@code Prepared} result
     * @throws IllegalArgumentException when the method rejects the request with {@code Review the
     *     items in your delivery cart.}; {@code Select a valid delivery date, cart and window.}
     * @throws IllegalStateException when the method rejects the request with {@code Delivery order
     *     preparation is disabled.}
     */
    @Transactional(readOnly = true)
    public Prepared prepare(DeliveryCapacityService.QuoteRequest request, long windowId) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryOrderPreparationService.class,
                        "prepare(DeliveryCapacityService.QuoteRequest,long)");
        try {
            return prepare(request, windowId, null);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryOrderPreparationService.class,
                    "prepare(DeliveryCapacityService.QuoteRequest,long)");
        }
    }

    /** Advisory public pricing: reuse the already verified capacity quote; never reserve stock. */
    @Transactional(readOnly = true)
    public DeliveryCapacityService.Quote withPriceEstimate(
            DeliveryCapacityService.QuoteRequest request, DeliveryCapacityService.Quote quote) {
        if (quote.provisionalWindows().isEmpty()) return quote;
        try {
            var prepared = prepare(request, quote.provisionalWindows().getFirst().id(), quote);
            return quote.withPriceEstimate(
                    new DeliveryCapacityService.PriceEstimate(
                            prepared.price().subtotal(), prepared.economics().fee()));
        } catch (IllegalArgumentException | IllegalStateException unavailable) {
            // Capacity is still advisory. Do not publish a fabricated fee when pricing fails.
            return quote;
        }
    }

    /** Prices a route-checked candidate with the same guardrails used for payment preparation. */
    @Transactional(readOnly = true)
    Prepared prepare(
            DeliveryCapacityService.QuoteRequest request,
            long windowId,
            DeliveryCapacityService.Quote verifiedQuote) {
        long started =
                MethodTiming.start(
                        DeliveryOrderPreparationService.class,
                        "prepare(DeliveryCapacityService.QuoteRequest,long,DeliveryCapacityService.Quote)");
        try {
            if (!flags.isDeliveryRiderHolds()
                    || !flags.isDeliveryAddressBoundaries()
                    || !capacity.enabled())
                throw new IllegalStateException("Delivery order preparation is disabled.");
            if (request == null
                    || request.serviceDate() == null
                    || request.items() == null
                    || windowId <= 0)
                throw new IllegalArgumentException(
                        "Select a valid delivery date, cart and window.");
            var quote = verifiedQuote == null ? capacity.quote(request) : verifiedQuote;
            var selected =
                    quote.provisionalWindows().stream()
                            .filter(window -> window.id() == windowId)
                            .findFirst()
                            .orElseThrow(
                                    () ->
                                            new IllegalArgumentException(
                                                    "Selected delivery window is unavailable."));
            var branch =
                    branches.findByIdAndActiveTrue(request.branchId())
                            .orElseThrow(
                                    () ->
                                            new IllegalArgumentException(
                                                    "Selected branch is unavailable."));
            if (!branch.isOperational() || branches.isOrderAcceptancePaused(branch.getId())) {
                throw new IllegalStateException(
                        "This branch has paused delivery. Choose another branch or try again"
                                + " later.");
            }
            if (request.items().stream()
                    .anyMatch(i -> i.mealSelections() != null && !i.mealSelections().isEmpty()))
                throw new IllegalArgumentException(
                        "App-exclusive meals currently support pickup only.");
            var items = validation.validatePickupCart(branch.getId(), request.items());
            if (items.size() != request.items().size() || items.stream().anyMatch(Objects::isNull))
                throw new IllegalArgumentException("Review the items in your delivery cart.");
            var validated = new ValidatedOrderData(branch, null, null, items);
            boolean collectTax = calculation.collectingTax();
            var price = calculation.calculateDelivery(items, collectTax);
            var road = quote.road();
            if (road != null && price.subtotal().compareTo(road.minimum()) < 0)
                throw new IllegalArgumentException(
                        "This delivery area requires a cart subtotal of ₹" + road.minimum() + ".");
            var assessment =
                    road == null ? economics.assess(price) : economics.assess(price, road.fee());
            if (!assessment.viable()) throw new IllegalStateException(assessment.alternative());
            return new Prepared(
                    validated,
                    calculation.withPaymentFee(price, branch, assessment.fee(), collectTax),
                    selected,
                    assessment,
                    road);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryOrderPreparationService.class,
                    "prepare(DeliveryCapacityService.QuoteRequest,long,DeliveryCapacityService.Quote)");
        }
    }

    /**
     * Immutable prepared data contract.
     *
     * @param validated the validated
     * @param price the price
     * @param window the window
     * @param economics the economics
     */
    public record Prepared(
            ValidatedOrderData validated,
            OrderCalculationResult price,
            DeliveryCapacityService.Window window,
            DeliveryEconomicsService.Assessment economics,
            ZoneLookupService.Offer road) {
        public Prepared(
                ValidatedOrderData validated,
                OrderCalculationResult price,
                DeliveryCapacityService.Window window,
                DeliveryEconomicsService.Assessment economics) {
            this(validated, price, window, economics, null);
        }
    }
}
