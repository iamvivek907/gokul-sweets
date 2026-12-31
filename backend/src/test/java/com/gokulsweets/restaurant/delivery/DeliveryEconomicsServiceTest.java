package com.gokulsweets.restaurant.delivery;

import static org.junit.jupiter.api.Assertions.*;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.order.service.model.OrderCalculationResult;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.List;

class DeliveryEconomicsServiceTest {
    private final EnhancementProperties flags = new EnhancementProperties();
    private final DeliveryEconomicsService service =
            new DeliveryEconomicsService(
                    flags, java.time.Clock.system(java.time.ZoneId.of("Asia/Kolkata")));

    private static OrderCalculationResult price(String subtotal) {
        var amount = new BigDecimal(subtotal);
        return new OrderCalculationResult(
                List.of(), amount, BigDecimal.ZERO, BigDecimal.ZERO, amount);
    }

    private void set(String field, String value) {
        ReflectionTestUtils.setField(
                service, field, field.equals("version") ? value : new BigDecimal(value));
    }

    private void configure() {
        flags.setDeliveryEconomics(true);
        set("version", "pilot-2026-09");
        ReflectionTestUtils.setField(service, "costValidUntil", "2099-12-31");
        set("foodRate", "0.40");
        set("packaging", "10");
        set("labour", "10");
        set("waste", "2");
        set("paymentRate", "0.02");
        set("journey", "30");
        set("remedy", "5");
        set("feeFloor", "15");
        set("feeCap", "40");
        set("minimumContribution", "10");
    }

    @Test
    void disabledDoesNotChargeExistingDelivery() {
        assertEquals(BigDecimal.ZERO, service.assess(price("100")).fee());
    }

    @Test
    void fairFloorAndTaxExcludedContribution() {
        configure();
        var assessment = service.assess(price("100"));
        assertTrue(assessment.viable());
        assertEquals(new BigDecimal("15.00"), assessment.fee());
        assertEquals(new BigDecimal("15.70"), assessment.contribution());
    }

    @Test
    void tinyBasketCannotExceedFeeCap() {
        configure();
        var assessment = service.assess(price("10"));
        assertFalse(assessment.viable());
        assertEquals(new BigDecimal("0.00"), assessment.fee());
        assertTrue(assessment.alternative().contains("pickup"));
    }

    @Test
    void invalidRatesAndMissingVersionFailClosed() {
        configure();
        set("foodRate", "1.01");
        assertThrows(IllegalStateException.class, () -> service.assess(price("100")));
        set("foodRate", "0.4");
        set("version", "");
        assertThrows(IllegalStateException.class, () -> service.assess(price("100")));
    }

    @Test
    void explicitTierPricingDoesNotInventCostSnapshots() {
        flags.setDeliveryEconomics(true);
        assertThrows(
                IllegalStateException.class,
                () -> service.assess(price("250"), new BigDecimal("20")));
        var fixed = service.assessPublishedTier(price("250"), new BigDecimal("20"));
        assertTrue(fixed.viable());
        assertFalse(fixed.costsKnown());
        assertEquals(new BigDecimal("20.00"), fixed.fee());
        flags.setDeliveryEconomics(false);
        assertThrows(
                IllegalStateException.class,
                () -> service.assessPublishedTier(price("250"), new BigDecimal("20")));
    }

    @Test
    void missingCostsFromApplicationPropertiesDoNotMasqueradeAsExplicitZero() throws Exception {
        var environment =
                new MockEnvironment()
                        .withProperty("DELIVERY_ECONOMICS_VERSION", "reviewed")
                        .withProperty("DELIVERY_ECONOMICS_COST_VALID_UNTIL", "2099-12-31");
        environment
                .getPropertySources()
                .addLast(new ResourcePropertySource("classpath:application.properties"));
        flags.setDeliveryEconomics(true);
        assertCostBinding(environment, false);

        for (String key :
                List.of(
                        "FOOD_COST_RATE",
                        "PACKAGING_COST",
                        "LABOUR_COST",
                        "WASTE_COST",
                        "PAYMENT_COST_RATE",
                        "JOURNEY_COST",
                        "REMEDY_COST",
                        "FEE_FLOOR",
                        "FEE_CAP",
                        "MINIMUM_CONTRIBUTION")) {
            environment.setProperty("DELIVERY_ECONOMICS_" + key, "0");
        }
        assertCostBinding(environment, true);
        environment.setProperty("DELIVERY_ECONOMICS_PACKAGING_COST", "");
        assertCostBinding(environment, false);
    }

    private void assertCostBinding(MockEnvironment environment, boolean known) {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.setEnvironment(environment);
            context.registerBean(EnhancementProperties.class, () -> flags);
            context.registerBean(java.time.Clock.class, java.time.Clock::systemUTC);
            context.registerBean(PropertySourcesPlaceholderConfigurer.class);
            context.register(DeliveryEconomicsService.class);
            context.refresh();
            var configured = context.getBean(DeliveryEconomicsService.class);
            assertEquals(known ? "READY" : "MISSING_COST_INPUTS", configured.configurationStatus());
            var fixed = configured.assessPublishedTier(price("250"), new BigDecimal("20"));
            assertTrue(fixed.viable());
            assertEquals(new BigDecimal("20.00"), fixed.fee());
            assertEquals(known, fixed.costsKnown());
            if (!known) {
                assertThrows(
                        IllegalStateException.class,
                        () -> configured.assess(price("250"), new BigDecimal("20")));
            }
        }
    }

    @Test
    void tierCompatibilityUsesStrictCheckoutFeeCapOnly() {
        configure();
        assertTrue(service.strictTierFeeCompatible(new BigDecimal("40.00")));
        assertFalse(service.strictTierFeeCompatible(new BigDecimal("40.01")));
        assertTrue(service.assessPublishedTier(price("250"), new BigDecimal("50")).viable());
        assertFalse(service.assess(price("250"), new BigDecimal("50")).viable());
    }

    @Test
    void explicitTierPricingRecordsActualCostsWhenKnown() {
        configure();
        var fixed = service.assessPublishedTier(price("100"), new BigDecimal("45"));
        assertTrue(fixed.viable());
        assertTrue(fixed.costsKnown());
        assertEquals(new BigDecimal("45.00"), fixed.fee());
        assertEquals(new BigDecimal("45.10"), fixed.contribution());
        assertFalse(service.assess(price("100"), new BigDecimal("45")).viable());
    }

    @Test
    void impossibleStrictPolicyDoesNotDisableFixedPricing() {
        configure();
        set("foodRate", "1");
        set("paymentRate", "0");
        assertEquals("IMPOSSIBLE_COST_POLICY", service.configurationStatus());
        assertFalse(service.strictTierFeeCompatible(BigDecimal.ZERO));
        assertThrows(IllegalStateException.class, () -> service.assess(price("1000")));
        assertTrue(service.assessPublishedTier(price("1000"), BigDecimal.TEN).viable());
        set("feeCap", "67");
        assertEquals("READY", service.configurationStatus());
        assertEquals(new BigDecimal("67.00"), service.assess(price("1000")).fee());
    }

    @Test
    void fullPaymentCostIncludesDeliveryAndCustomerSurcharge() {
        configure();
        var fixed =
                service.assessPublishedTier(
                        price("500"), new BigDecimal("50"), new BigDecimal("2"));
        assertEquals(new BigDecimal("50.00"), fixed.fee());
        assertEquals(new BigDecimal("11.22"), fixed.paymentCost());
        set("minimumContribution", "41");
        assertFalse(service.assess(price("100")).viable());
        set("feeCap", "50");
        assertEquals(new BigDecimal("40.82"), service.assess(price("100")).fee());
        var strict = service.assess(price("100"), BigDecimal.ZERO, new BigDecimal("2"));
        assertTrue(strict.viable());
        assertEquals(new BigDecimal("40.87"), strict.fee());
        assertEquals(new BigDecimal("41.00"), strict.contribution());
    }

    @Test
    void extremeProcessingRateStillFindsExactLowestPaise() {
        configure();
        for (String field :
                List.of(
                        "foodRate",
                        "packaging",
                        "labour",
                        "waste",
                        "journey",
                        "remedy",
                        "feeFloor")) set(field, "0");
        set("paymentRate", "0.90");
        set("feeCap", "200");
        set("minimumContribution", "2.50");
        BigDecimal expected = null;
        for (int cents = 0; cents <= 20000; cents++) {
            BigDecimal fee = BigDecimal.valueOf(cents, 2);
            BigDecimal base = new BigDecimal("100").add(fee);
            BigDecimal surcharge =
                    base.multiply(new BigDecimal("0.10"))
                            .setScale(2, java.math.RoundingMode.HALF_UP);
            BigDecimal processing =
                    base.add(surcharge)
                            .multiply(new BigDecimal("0.90"))
                            .setScale(2, java.math.RoundingMode.HALF_UP);
            if (base.subtract(processing).compareTo(new BigDecimal("2.50")) >= 0) {
                expected = fee;
                break;
            }
        }
        assertNotNull(expected);
        assertEquals(expected, service.assess(price("100"), BigDecimal.ZERO, BigDecimal.TEN).fee());
    }

    @Test
    void fixedSnapshotsDoNotRequireStrictOnlyControls() {
        configure();
        ReflectionTestUtils.setField(service, "feeCap", null);
        assertEquals("READY", service.costSnapshotStatus());
        assertEquals("MISSING_COST_INPUTS", service.configurationStatus());
        assertTrue(service.assessPublishedTier(price("100"), new BigDecimal("45")).costsKnown());
        assertFalse(service.strictTierFeeCompatible(BigDecimal.ZERO));
        set("feeCap", "1");
        assertEquals("INVALID_COST_POLICY", service.configurationStatus());
        assertTrue(service.assessPublishedTier(price("100"), new BigDecimal("45")).costsKnown());
        ReflectionTestUtils.setField(service, "packaging", null);
        assertFalse(service.assessPublishedTier(price("100"), new BigDecimal("45")).costsKnown());
    }

    @Test
    void impossibleSurchargeAdjustedPolicyAndOversizedSnapshotAreHandled() {
        configure();
        set("foodRate", "0.98");
        set("paymentRate", "0.02");
        for (String field : java.util.List.of("packaging", "labour", "waste", "journey", "remedy"))
            set(field, "0");
        set("minimumContribution", "39.20");
        assertEquals("READY", service.configurationStatus());
        assertEquals("IMPOSSIBLE_COST_POLICY", service.configurationStatus(BigDecimal.TEN));
        set("packaging", "10000000000");
        assertEquals("INVALID_COST_POLICY", service.costSnapshotStatus());
        var fixed = service.assessPublishedTier(price("100"), BigDecimal.TEN);
        assertTrue(fixed.viable());
        assertFalse(fixed.costsKnown());
    }
}
