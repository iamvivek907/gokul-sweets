package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.delivery.topology.ZoneLookupService;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.service.model.OrderCalculationResult;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Versioned pilot assumptions. A missing or stale cost input fails closed before payment. */
@Service
public class DeliveryEconomicsService {

    private final EnhancementProperties flags;

    private final java.time.Clock clock;

    @Value("${delivery.economics.cost-valid-until:}")
    private String costValidUntil;

    @Value("${delivery.economics.version:}")
    private String version;

    @Value("${delivery.economics.food-cost-rate:}")
    private BigDecimal foodRate;

    @Value("${delivery.economics.packaging-cost:}")
    private BigDecimal packaging;

    @Value("${delivery.economics.labour-cost:}")
    private BigDecimal labour;

    @Value("${delivery.economics.waste-cost:}")
    private BigDecimal waste;

    @Value("${delivery.economics.payment-cost-rate:}")
    private BigDecimal paymentRate;

    @Value("${delivery.economics.journey-cost:}")
    private BigDecimal journey;

    @Value("${delivery.economics.remedy-cost:}")
    private BigDecimal remedy;

    @Value("${delivery.economics.fee-floor:}")
    private BigDecimal feeFloor;

    @Value("${delivery.economics.fee-cap:}")
    private BigDecimal feeCap;

    @Value("${delivery.economics.minimum-contribution:}")
    private BigDecimal minimumContribution;

    /**
     * Creates a delivery economics service instance.
     *
     * @param flags the flags
     * @param inventoryClock the inventory clock
     */
    public DeliveryEconomicsService(EnhancementProperties flags, java.time.Clock inventoryClock) {
        this.flags = flags;
        this.clock = inventoryClock;
    }

    /**
     * Immutable assessment data contract.
     *
     * @param version the version
     * @param foodCost the food cost
     * @param packagingCost the packaging cost
     * @param labourCost the labour cost
     * @param wasteCost the waste cost
     * @param paymentCost the payment cost
     * @param journeyCost the journey cost
     * @param remedyCost the remedy cost
     * @param fee the fee
     * @param contribution the contribution
     * @param viable the viable
     * @param alternative the alternative
     */
    public record Assessment(
            String version,
            BigDecimal foodCost,
            BigDecimal packagingCost,
            BigDecimal labourCost,
            BigDecimal wasteCost,
            BigDecimal paymentCost,
            BigDecimal journeyCost,
            BigDecimal remedyCost,
            BigDecimal fee,
            BigDecimal contribution,
            boolean viable,
            String alternative,
            boolean costsKnown) {
        public Assessment(
                String version,
                BigDecimal foodCost,
                BigDecimal packagingCost,
                BigDecimal labourCost,
                BigDecimal wasteCost,
                BigDecimal paymentCost,
                BigDecimal journeyCost,
                BigDecimal remedyCost,
                BigDecimal fee,
                BigDecimal contribution,
                boolean viable,
                String alternative) {
            this(
                    version,
                    foodCost,
                    packagingCost,
                    labourCost,
                    wasteCost,
                    paymentCost,
                    journeyCost,
                    remedyCost,
                    fee,
                    contribution,
                    viable,
                    alternative,
                    true);
        }
    }

    /** Returns readiness of actual cost estimates, independently of strict fee controls. */
    public String costSnapshotStatus() {
        long started = MethodTiming.start(DeliveryEconomicsService.class, "costSnapshotStatus()");
        try {
            if (!flags.isDeliveryEconomics()) return "DISABLED";
            if (version == null || !version.matches("[A-Za-z0-9._-]{1,60}"))
                return "MISSING_COST_VERSION";
            try {
                if (java.time.LocalDate.parse(costValidUntil)
                        .isBefore(java.time.LocalDate.now(clock))) return "COST_REVIEW_EXPIRED";
            } catch (java.time.DateTimeException | NullPointerException e) {
                return "MISSING_COST_VALIDITY";
            }
            for (BigDecimal input :
                    new BigDecimal[] {
                        foodRate, packaging, labour, waste, paymentRate, journey, remedy
                    }) {
                if (input == null) return "MISSING_COST_INPUTS";
                if (input.signum() < 0) return "INVALID_COST_POLICY";
            }
            return foodRate.compareTo(BigDecimal.ONE) > 0
                            || paymentRate.compareTo(BigDecimal.ONE) > 0
                    ? "INVALID_COST_POLICY"
                    : "READY";
        } finally {
            MethodTiming.finish(started, DeliveryEconomicsService.class, "costSnapshotStatus()");
        }
    }

    /** Strict pricing additionally requires valid fee and contribution controls. */
    public String configurationStatus() {
        long started = MethodTiming.start(DeliveryEconomicsService.class, "configurationStatus()");
        try {
            String costs = costSnapshotStatus();
            if (!"READY".equals(costs)) return costs;
            for (BigDecimal input : new BigDecimal[] {feeFloor, feeCap, minimumContribution}) {
                if (input == null) return "MISSING_COST_INPUTS";
                if (input.signum() < 0) return "INVALID_COST_POLICY";
            }
            return feeFloor.compareTo(feeCap) > 0 ? "INVALID_COST_POLICY" : "READY";
        } finally {
            MethodTiming.finish(started, DeliveryEconomicsService.class, "configurationStatus()");
        }
    }

    /** Checks only pricing constraints that cannot be changed by adding items to the cart. */
    public boolean pricingFeasible(ZoneLookupService.Offer road) {
        long started =
                MethodTiming.start(
                        DeliveryEconomicsService.class, "pricingFeasible(ZoneLookupService.Offer)");
        try {
            if (!flags.isDeliveryEconomics()) return road == null;
            if (road == null) return strictTierFeeCompatible(BigDecimal.ZERO);
            if (road.publishedTierPricing()) return road.fee() != null && road.fee().signum() >= 0;
            return strictTierFeeCompatible(road.fee());
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryEconomicsService.class,
                    "pricingFeasible(ZoneLookupService.Offer)");
        }
    }

    /** Checks the cart-independent part of strict pricing using checkout's rounding rule. */
    public boolean strictTierFeeCompatible(BigDecimal roadFee) {
        long started =
                MethodTiming.start(
                        DeliveryEconomicsService.class, "strictTierFeeCompatible(BigDecimal)");
        try {
            return "READY".equals(configurationStatus())
                    && roadFee != null
                    && roadFee.signum() >= 0
                    && money(feeFloor.max(roadFee)).compareTo(feeCap) <= 0;
        } finally {
            MethodTiming.finish(
                    started, DeliveryEconomicsService.class, "strictTierFeeCompatible(BigDecimal)");
        }
    }

    /**
     * Only a confirmed, current routed offer can opt into owner-approved fixed pricing.
     * Absent/expired cost inputs never create fictitious contribution snapshots.
     */
    public Assessment assessPublishedTier(OrderCalculationResult price, BigDecimal roadFee) {
        long started =
                MethodTiming.start(
                        DeliveryEconomicsService.class,
                        "assessPublishedTier(OrderCalculationResult,BigDecimal)");
        try {
            if (!flags.isDeliveryEconomics() || roadFee == null || roadFee.signum() < 0)
                throw new IllegalStateException("Delivery pricing is not configured.");
            BigDecimal fee = money(roadFee);
            if (!"READY".equals(costSnapshotStatus())) {
                return new Assessment(
                        "published-tier-no-cost",
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        fee,
                        BigDecimal.ZERO,
                        true,
                        null,
                        false);
            }
            BigDecimal food = money(price.subtotal().multiply(foodRate));
            BigDecimal processing = money(price.totalAmount().multiply(paymentRate));
            BigDecimal costs =
                    food.add(packaging)
                            .add(labour)
                            .add(waste)
                            .add(processing)
                            .add(journey)
                            .add(remedy);
            return new Assessment(
                    version,
                    food,
                    money(packaging),
                    money(labour),
                    money(waste),
                    processing,
                    money(journey),
                    money(remedy),
                    fee,
                    money(price.subtotal().add(fee).subtract(costs)),
                    true,
                    null,
                    true);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryEconomicsService.class,
                    "assessPublishedTier(OrderCalculationResult,BigDecimal)");
        }
    }

    /**
     * Assesses delivery economics data and returns the {@code Assessment} result.
     *
     * @param price the price supplied to this method
     * @return the {@code Assessment} result
     * @throws IllegalStateException when the method rejects the request with {@code Delivery cost
     *     inputs are stale; choose pickup instead.}; {@code Delivery cost policy is invalid.};
     *     {@code Delivery cost validity date is missing; choose pickup instead.}; {@code Delivery
     *     cost version is missing; choose pickup instead.}; {@code Delivery costs are not
     *     configured.}
     */
    public Assessment assess(OrderCalculationResult price) {
        final long started =
                MethodTiming.start(
                        DeliveryEconomicsService.class, "assess(OrderCalculationResult)");
        try {
            return assess(price, null);
        } finally {
            MethodTiming.finish(
                    started, DeliveryEconomicsService.class, "assess(OrderCalculationResult)");
        }
    }

    /** The published tier can raise the fee floor, subject to the configured checkout fee cap. */
    public Assessment assess(OrderCalculationResult price, BigDecimal roadFee) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(
                        DeliveryEconomicsService.class,
                        "assess(OrderCalculationResult,BigDecimal)");
        try {
            if (!flags.isDeliveryEconomics() && roadFee != null)
                throw new IllegalStateException(
                        "Delivery costs are not configured. Choose pickup.");
            if (!flags.isDeliveryEconomics())
                return new Assessment(
                        "legacy",
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        true,
                        null);
            switch (configurationStatus()) {
                case "READY" -> {}
                case "MISSING_COST_VERSION" ->
                        throw new IllegalStateException(
                                "Delivery cost version is missing; choose pickup instead.");
                case "COST_REVIEW_EXPIRED" ->
                        throw new IllegalStateException(
                                "Delivery cost inputs are stale; choose pickup instead.");
                case "MISSING_COST_VALIDITY" ->
                        throw new IllegalStateException(
                                "Delivery cost validity date is missing; choose pickup instead.");
                default -> throw new IllegalStateException("Delivery cost policy is invalid.");
            }
            BigDecimal food = money(price.subtotal().multiply(foodRate));
            BigDecimal processing = money(price.totalAmount().multiply(paymentRate));
            BigDecimal costs =
                    food.add(packaging)
                            .add(labour)
                            .add(waste)
                            .add(processing)
                            .add(journey)
                            .add(remedy);
            BigDecimal needed = costs.add(minimumContribution).subtract(price.subtotal());
            BigDecimal fee =
                    money(needed.max(feeFloor).max(roadFee == null ? BigDecimal.ZERO : roadFee));
            boolean viable = fee.compareTo(feeCap) <= 0;
            if (!viable) fee = BigDecimal.ZERO.setScale(2);
            BigDecimal contribution = money(price.subtotal().add(fee).subtract(costs));
            return new Assessment(
                    version,
                    food,
                    money(packaging),
                    money(labour),
                    money(waste),
                    processing,
                    money(journey),
                    money(remedy),
                    fee,
                    contribution,
                    viable,
                    viable
                            ? null
                            : "This trip is not viable at a fair delivery fee. Choose pickup or"
                                    + " another available window.");
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryEconomicsService.class,
                    "assess(OrderCalculationResult,BigDecimal)");
        }
    }

    /**
     * Rounds the monetary amount to two decimal places using half-up rounding.
     *
     * @param value the value supplied to this method
     * @return the value of {@code value.setScale(2, RoundingMode.HALF_UP)}
     */
    private static BigDecimal money(BigDecimal value) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(DeliveryEconomicsService.class, "money(BigDecimal)");
        try {
            return value.setScale(2, RoundingMode.HALF_UP);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, DeliveryEconomicsService.class, "money(BigDecimal)");
        }
    }
}
