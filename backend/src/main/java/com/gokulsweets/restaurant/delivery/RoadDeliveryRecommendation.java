package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.delivery.topology.ZoneLookupService;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.dto.CreateOrderItemRequest;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Optional;

/** Recommends the earliest feasible delivery without changing the customer's cart or branch. */
@Service
@RequiredArgsConstructor
public class RoadDeliveryRecommendation {
    private final ZoneLookupService topology;
    private final DeliveryCapacityService capacity;
    private final DeliveryOrderPreparationService preparation;

    /** A branch, the first feasible window and the current fee and minimum presented for review. */
    public record Option(
            long branchId,
            String branchName,
            DeliveryCapacityService.Window window,
            LocalDateTime expectedAt,
            BigDecimal deliveryFee,
            BigDecimal minimum) {}

    /**
     * Compares published spatial coverage and baseline without issuing a reservation or a token.
     */
    public MapComparison compare(DeliveryCapacityService.QuoteRequest request) {
        long started =
                MethodTiming.start(
                        RoadDeliveryRecommendation.class,
                        "compare(DeliveryCapacityService.QuoteRequest)");
        try {
            if (topology.pilot(request.branchId()))
                throw new org.springframework.web.server.ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT,
                        "Switch to review only to compare against baseline.");
            var baseline = capacity.quote(request);
            var routes =
                    topology.shadow(
                            request.latitude(),
                            request.longitude(),
                            request.branchId(),
                            request.items().stream()
                                    .map(CreateOrderItemRequest::productId)
                                    .toList());
            var road = routes.candidates().stream().findFirst().orElse(null);
            return new MapComparison(
                    baseline.notice(),
                    baseline.provisionalWindows(),
                    routes,
                    road == null ? Optional.empty() : price(request, road));
        } finally {
            MethodTiming.finish(
                    started,
                    RoadDeliveryRecommendation.class,
                    "compare(DeliveryCapacityService.QuoteRequest)");
        }
    }

    /** The two paths use the same inventory, branch, window and economics rules. */
    public record MapComparison(
            String baselineNotice,
            java.util.List<DeliveryCapacityService.Window> baselineWindows,
            ZoneLookupService.Result roadCoverage,
            Optional<Option> routedOption) {}

    /**
     * Coordinates and cart items remain in the request body and are never part of the network URL.
     */
    public Optional<Option> best(DeliveryCapacityService.QuoteRequest request) {
        long started =
                MethodTiming.start(
                        RoadDeliveryRecommendation.class,
                        "best(DeliveryCapacityService.QuoteRequest)");
        try {
            if (!capacity.enabled()
                    || !topology.pilot(request.branchId())
                    || request.latitude() == null
                    || request.longitude() == null) return Optional.empty();
            var routes =
                    topology.check(
                            request.latitude(),
                            request.longitude(),
                            null,
                            null,
                            request.items().stream()
                                    .map(CreateOrderItemRequest::productId)
                                    .toList());
            var viable = new ArrayList<Option>();
            for (var route : routes.candidates()) {
                var candidate =
                        new DeliveryCapacityService.QuoteRequest(
                                route.branchId(),
                                request.locality(),
                                request.postalCode(),
                                request.serviceDate(),
                                request.items(),
                                request.latitude(),
                                request.longitude());
                price(candidate, route).ifPresent(viable::add);
            }
            return viable.stream()
                    .min(
                            Comparator.comparing(Option::expectedAt)
                                    .thenComparingLong(Option::branchId));
        } finally {
            MethodTiming.finish(
                    started,
                    RoadDeliveryRecommendation.class,
                    "best(DeliveryCapacityService.QuoteRequest)");
        }
    }

    /** Applies live branch checks and pricing to the first otherwise eligible window. */
    private Optional<Option> price(
            DeliveryCapacityService.QuoteRequest candidate, ZoneLookupService.Offer route) {
        long started =
                MethodTiming.start(
                        RoadDeliveryRecommendation.class,
                        "price(DeliveryCapacityService.QuoteRequest,ZoneLookupService.Offer)");
        try {
            var quote = capacity.quote(candidate, route);
            if (quote.provisionalWindows().isEmpty()) return Optional.empty();
            var window = quote.provisionalWindows().getFirst();
            try {
                var priced = preparation.prepare(candidate, window.id(), quote);
                return Optional.of(
                        new Option(
                                route.branchId(),
                                route.branchName(),
                                window,
                                window.serviceDate()
                                        .atTime(window.startsAt())
                                        .plusMinutes(route.preparationMins())
                                        .plusSeconds(route.travelSeconds()),
                                priced.economics().fee(),
                                route.minimum()));
            } catch (IllegalArgumentException | IllegalStateException ineligible) {
                return Optional.empty();
            }
        } finally {
            MethodTiming.finish(
                    started,
                    RoadDeliveryRecommendation.class,
                    "price(DeliveryCapacityService.QuoteRequest,ZoneLookupService.Offer)");
        }
    }
}
