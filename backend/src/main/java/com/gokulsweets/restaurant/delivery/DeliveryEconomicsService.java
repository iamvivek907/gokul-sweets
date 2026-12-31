package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.delivery.topology.ZoneLookupService;
import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.service.PaymentFeePricing;
import com.gokulsweets.restaurant.order.service.model.OrderCalculationResult;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Versioned pilot assumptions. A missing or stale cost input fails closed before payment. */
@Service
public class DeliveryEconomicsService {

    private static final BigDecimal SNAPSHOT_MAX = new BigDecimal("9999999999.99");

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
            return fixedCosts().compareTo(SNAPSHOT_MAX) > 0
                            || foodRate.compareTo(BigDecimal.ONE) > 0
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
            return configurationStatus(BigDecimal.ZERO);
        } finally {
            MethodTiming.finish(started, DeliveryEconomicsService.class, "configurationStatus()");
        }
    }

    /** Conservative cart-independent feasibility bound including the customer payment surcharge. */
    public String configurationStatus(BigDecimal surchargeRate) {
        long started =
                MethodTiming.start(
                        DeliveryEconomicsService.class, "configurationStatus(BigDecimal)");
        try {
            String costs = costSnapshotStatus();
            if (!"READY".equals(costs)) return costs;
            for (BigDecimal input : new BigDecimal[] {feeFloor, feeCap, minimumContribution}) {
                if (input == null) return "MISSING_COST_INPUTS";
                if (input.signum() < 0) return "INVALID_COST_POLICY";
            }
            if (feeFloor.setScale(2, RoundingMode.CEILING).compareTo(feeCap) > 0
                    || feeCap.compareTo(new BigDecimal("99999999.99")) > 0)
                return "INVALID_COST_POLICY";
            // Ignore tax and allow for all rounding errors to obtain a safe upper bound.
            BigDecimal effectiveRate =
                    paymentRate.multiply(BigDecimal.ONE.add(surchargeRate.movePointLeft(2)));
            if (foodRate.add(effectiveRate).compareTo(BigDecimal.ONE) >= 0) {
                BigDecimal cap = feeCap.setScale(2, RoundingMode.DOWN);
                BigDecimal maximumNetFee =
                        cap.multiply(BigDecimal.ONE.subtract(effectiveRate))
                                .max(BigDecimal.ZERO)
                                .add(
                                        new BigDecimal("0.005")
                                                .multiply(new BigDecimal("2").add(paymentRate)))
                                .setScale(2, RoundingMode.FLOOR);
                if (maximumNetFee.subtract(fixedCosts()).compareTo(minimumContribution) < 0)
                    return "IMPOSSIBLE_COST_POLICY";
            }
            return "READY";
        } finally {
            MethodTiming.finish(
                    started, DeliveryEconomicsService.class, "configurationStatus(BigDecimal)");
        }
    }

    /** Reads the exact configured customer payment fee, as used at checkout. */
    public static BigDecimal branchSurcharge(JdbcTemplate jdbc, long branch) {
        long started =
                MethodTiming.start(
                        DeliveryEconomicsService.class, "branchSurcharge(JdbcTemplate,long)");
        try {
            return jdbc.queryForObject(
                    "SELECT CASE WHEN online_payment_fee_enabled THEN online_payment_fee_rate ELSE"
                            + " 0 END FROM branches WHERE id=?",
                    BigDecimal.class,
                    branch);
        } finally {
            MethodTiming.finish(
                    started, DeliveryEconomicsService.class, "branchSurcharge(JdbcTemplate,long)");
        }
    }

    /** Checks only pricing constraints that cannot be changed by adding items to the cart. */
    public boolean pricingFeasible(ZoneLookupService.Offer road) {
        long started =
                MethodTiming.start(
                        DeliveryEconomicsService.class, "pricingFeasible(ZoneLookupService.Offer)");
        try {
            return pricingFeasible(road, BigDecimal.ZERO);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryEconomicsService.class,
                    "pricingFeasible(ZoneLookupService.Offer)");
        }
    }

    /** Applies the actual branch surcharge policy. */
    public boolean pricingFeasible(ZoneLookupService.Offer road, BigDecimal surchargeRate) {
        long started =
                MethodTiming.start(
                        DeliveryEconomicsService.class,
                        "pricingFeasible(ZoneLookupService.Offer,BigDecimal)");
        try {
            if (!flags.isDeliveryEconomics()) return road == null;
            if (road == null) return strictTierFeeCompatible(BigDecimal.ZERO, surchargeRate);
            if (road.publishedTierPricing()) return road.fee() != null && road.fee().signum() >= 0;
            return strictTierFeeCompatible(road.fee(), surchargeRate);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryEconomicsService.class,
                    "pricingFeasible(ZoneLookupService.Offer,BigDecimal)");
        }
    }

    /** Checks the cart-independent part of strict pricing using checkout's rounding rule. */
    public boolean strictTierFeeCompatible(BigDecimal roadFee) {
        long started =
                MethodTiming.start(
                        DeliveryEconomicsService.class, "strictTierFeeCompatible(BigDecimal)");
        try {
            return strictTierFeeCompatible(roadFee, BigDecimal.ZERO);
        } finally {
            MethodTiming.finish(
                    started, DeliveryEconomicsService.class, "strictTierFeeCompatible(BigDecimal)");
        }
    }

    /** Applies the actual branch surcharge policy. */
    public boolean strictTierFeeCompatible(BigDecimal roadFee, BigDecimal surchargeRate) {
        long started =
                MethodTiming.start(
                        DeliveryEconomicsService.class,
                        "strictTierFeeCompatible(BigDecimal,BigDecimal)");
        try {
            return "READY".equals(configurationStatus(surchargeRate))
                    && roadFee != null
                    && roadFee.signum() >= 0
                    && feeFloor.max(roadFee).setScale(2, RoundingMode.CEILING).compareTo(feeCap)
                            <= 0;
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryEconomicsService.class,
                    "strictTierFeeCompatible(BigDecimal,BigDecimal)");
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
            return assessPublishedTier(price, roadFee, BigDecimal.ZERO);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryEconomicsService.class,
                    "assessPublishedTier(OrderCalculationResult,BigDecimal)");
        }
    }

    /** Assesses fixed pricing against the complete payment, including any customer surcharge. */
    public Assessment assessPublishedTier(
            OrderCalculationResult price, BigDecimal roadFee, BigDecimal surchargeRate) {
        long started =
                MethodTiming.start(
                        DeliveryEconomicsService.class,
                        "assessPublishedTier(OrderCalculationResult,BigDecimal,BigDecimal)");
        try {
            if (!flags.isDeliveryEconomics() || roadFee == null || roadFee.signum() < 0)
                throw new IllegalStateException("Delivery pricing is not configured.");
            BigDecimal fee = money(roadFee);
            boolean known = "READY".equals(costSnapshotStatus());
            BigDecimal food = known ? money(price.subtotal().multiply(foodRate)) : BigDecimal.ZERO;
            BigDecimal processing =
                    known ? processingCost(price, fee, surchargeRate) : BigDecimal.ZERO;
            BigDecimal costs = known ? food.add(fixedCosts()).add(processing) : BigDecimal.ZERO;
            BigDecimal contribution = money(price.subtotal().add(fee).subtract(costs));
            if (!known
                    || food.abs().compareTo(SNAPSHOT_MAX) > 0
                    || processing.abs().compareTo(SNAPSHOT_MAX) > 0
                    || contribution.abs().compareTo(SNAPSHOT_MAX) > 0) {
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
                    true,
                    null,
                    true);
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryEconomicsService.class,
                    "assessPublishedTier(OrderCalculationResult,BigDecimal,BigDecimal)");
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
            return assess(price, roadFee, BigDecimal.ZERO);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    DeliveryEconomicsService.class,
                    "assess(OrderCalculationResult,BigDecimal)");
        }
    }

    /** Finds the lowest fee meeting the contribution target including the full payment cost. */
    public Assessment assess(
            OrderCalculationResult price, BigDecimal roadFee, BigDecimal surchargeRate) {
        long started =
                MethodTiming.start(
                        DeliveryEconomicsService.class,
                        "assess(OrderCalculationResult,BigDecimal,BigDecimal)");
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
            switch (configurationStatus(surchargeRate)) {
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
            BigDecimal fixed = food.add(fixedCosts());
            BigDecimal target = minimumContribution.setScale(2, RoundingMode.CEILING);
            long minimum =
                    feeFloor.max(roadFee == null ? BigDecimal.ZERO : roadFee)
                            .setScale(2, RoundingMode.CEILING)
                            .movePointRight(2)
                            .longValueExact();
            long maximum = feeCap.setScale(2, RoundingMode.DOWN).movePointRight(2).longValueExact();
            long selected =
                    lowestFeasibleFee(price, surchargeRate, fixed, target, minimum, maximum);
            boolean viable = selected >= 0;
            BigDecimal fee = BigDecimal.valueOf(viable ? selected : 0, 2);
            BigDecimal processing = processingCost(price, fee, surchargeRate);
            BigDecimal contribution =
                    money(price.subtotal().add(fee).subtract(fixed).subtract(processing));
            if (food.abs().compareTo(SNAPSHOT_MAX) > 0
                    || processing.abs().compareTo(SNAPSHOT_MAX) > 0
                    || contribution.abs().compareTo(SNAPSHOT_MAX) > 0)
                throw new IllegalStateException("Delivery cost exceeds supported limits.");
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
                    started,
                    DeliveryEconomicsService.class,
                    "assess(OrderCalculationResult,BigDecimal,BigDecimal)");
        }
    }

    /** Sums the same rounded cost components that will be persisted in the snapshot. */
    private BigDecimal fixedCosts() {
        long started = MethodTiming.start(DeliveryEconomicsService.class, "fixedCosts()");
        try {
            return money(packaging)
                    .add(money(labour))
                    .add(money(waste))
                    .add(money(journey))
                    .add(money(remedy));
        } finally {
            MethodTiming.finish(started, DeliveryEconomicsService.class, "fixedCosts()");
        }
    }

    /** Gateway processing applies to the gross amount actually charged, including the surcharge. */
    private BigDecimal processingCost(
            OrderCalculationResult price, BigDecimal fee, BigDecimal surchargeRate) {
        long started =
                MethodTiming.start(
                        DeliveryEconomicsService.class,
                        "processingCost(OrderCalculationResult,BigDecimal,BigDecimal)");
        try {
            BigDecimal base = price.totalAmount().add(fee);
            return money(
                    base.add(PaymentFeePricing.fee(base, surchargeRate)).multiply(paymentRate));
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryEconomicsService.class,
                    "processingCost(OrderCalculationResult,BigDecimal,BigDecimal)");
        }
    }

    /** Tests exact rounded contribution at a fee expressed in whole paise. */
    private boolean meetsTarget(
            OrderCalculationResult price,
            BigDecimal surchargeRate,
            BigDecimal fixed,
            BigDecimal target,
            long cents) {
        long started =
                MethodTiming.start(
                        DeliveryEconomicsService.class,
                        "meetsTarget(OrderCalculationResult,BigDecimal,BigDecimal,BigDecimal,long)");
        try {
            BigDecimal fee = BigDecimal.valueOf(cents, 2);
            return price.subtotal()
                            .add(fee)
                            .subtract(fixed)
                            .subtract(processingCost(price, fee, surchargeRate))
                            .compareTo(target)
                    >= 0;
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryEconomicsService.class,
                    "meetsTarget(OrderCalculationResult,BigDecimal,BigDecimal,BigDecimal,long)");
        }
    }

    /**
     * Ordinary gateway rates have monotonic net contribution. For extreme rates, rounding a
     * customer surcharge can make contribution non-monotonic by a paise; solve exactly over its
     * 10,000-paise period instead of relying on an unsafe binary search. The surcharge percentage
     * is stored to two decimals (0–10), so each ₹100 step increases it by precisely the rate in
     * rupees. Each residue class is linear before processor-cost rounding.
     */
    private long lowestFeasibleFee(
            OrderCalculationResult price,
            BigDecimal surchargeRate,
            BigDecimal fixed,
            BigDecimal target,
            long minimum,
            long maximum) {
        long started =
                MethodTiming.start(
                        DeliveryEconomicsService.class,
                        "lowestFeasibleFee(OrderCalculationResult,BigDecimal,BigDecimal,BigDecimal,long,long)");
        try {
            if (minimum > maximum) return -1;
            if (meetsTarget(price, surchargeRate, fixed, target, minimum)) return minimum;
            if (surchargeRate.signum() == 0 || paymentRate.compareTo(new BigDecimal("0.5")) <= 0) {
                if (!meetsTarget(price, surchargeRate, fixed, target, maximum)) return -1;
                long low = minimum, high = maximum;
                while (low < high) {
                    long middle = low + (high - low) / 2;
                    if (meetsTarget(price, surchargeRate, fixed, target, middle)) high = middle;
                    else low = middle + 1;
                }
                return low;
            }
            BigDecimal delta =
                    new BigDecimal("100")
                            .subtract(
                                    new BigDecimal("100").add(surchargeRate).multiply(paymentRate));
            long best = -1;
            for (long offset = 0; offset < 10000 && minimum + offset <= maximum; offset++) {
                long first = minimum + offset;
                if (best >= 0 && first >= best) break;
                BigDecimal fee = BigDecimal.valueOf(first, 2);
                BigDecimal base = price.totalAmount().add(fee);
                BigDecimal raw =
                        base.add(PaymentFeePricing.fee(base, surchargeRate)).multiply(paymentRate);
                // HALF_UP rounds an exact half-paise upward, so the upper bound is exclusive.
                BigDecimal slack =
                        price.subtotal()
                                .add(fee)
                                .subtract(fixed)
                                .subtract(target)
                                .add(new BigDecimal("0.005"))
                                .subtract(raw);
                long candidate = first;
                if (slack.signum() <= 0) {
                    if (delta.signum() <= 0) continue;
                    BigDecimal steps =
                            slack.negate().divide(delta, 0, RoundingMode.FLOOR).add(BigDecimal.ONE);
                    if (steps.compareTo(BigDecimal.valueOf((maximum - first) / 10000)) > 0)
                        continue;
                    candidate += 10000 * steps.longValueExact();
                }
                if ((best < 0 || candidate < best)
                        && meetsTarget(price, surchargeRate, fixed, target, candidate))
                    best = candidate;
            }
            return best;
        } finally {
            MethodTiming.finish(
                    started,
                    DeliveryEconomicsService.class,
                    "lowestFeasibleFee(OrderCalculationResult,BigDecimal,BigDecimal,BigDecimal,long,long)");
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
