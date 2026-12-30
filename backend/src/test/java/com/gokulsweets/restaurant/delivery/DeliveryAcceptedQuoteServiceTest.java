package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.delivery.topology.ZoneLookupService;
import com.gokulsweets.restaurant.order.dto.CreateOrderItemRequest;
import com.gokulsweets.restaurant.order.service.model.CalculatedOrderItem;
import com.gokulsweets.restaurant.order.service.model.OrderCalculationResult;
import com.gokulsweets.restaurant.product.Product;
import com.gokulsweets.restaurant.product.ProductSaleMode;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

class DeliveryAcceptedQuoteServiceTest {
    private final EnhancementProperties flags = new EnhancementProperties();
    private final DeliveryOrderPreparationService preparation =
            mock(DeliveryOrderPreparationService.class);
    private final Clock now = Clock.fixed(Instant.parse("2026-09-27T10:00:00Z"), ZoneOffset.UTC);
    private final DeliveryAcceptedQuoteService service =
            new DeliveryAcceptedQuoteService(flags, preparation, now);

    @Test
    void signsExactCartAddressWindowAndPriceAndExpires() {
        flags.setDeliveryAcceptedQuote(true);
        flags.setDeliveryRiderHolds(true);
        flags.setDeliveryAddressBoundaries(true);
        ReflectionTestUtils.setField(
                service, "signingKey", "delivery-quote-test-signing-key-at-least-32-characters");
        var product = new Product();
        product.setId(42L);
        var amount = new BigDecimal("100.00");
        var price =
                new OrderCalculationResult(
                        List.of(
                                new CalculatedOrderItem(
                                        product,
                                        ProductSaleMode.UNIT,
                                        1,
                                        null,
                                        amount,
                                        BigDecimal.ZERO,
                                        BigDecimal.ZERO,
                                        amount)),
                        amount,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        amount);
        var quote =
                new DeliveryCapacityService.QuoteRequest(
                        1L,
                        "Hazratganj",
                        "226001",
                        LocalDate.of(2026, 9, 28),
                        List.of(new CreateOrderItemRequest(42L, 1, null)),
                        26.85,
                        80.94);
        var draft =
                new DeliveryOrderCreationService.CreateRequest(
                        quote, 2L, "Customer", "9999999999", "12 Main Road", null);
        var window =
                new DeliveryCapacityService.Window(
                        2L,
                        1L,
                        quote.serviceDate(),
                        LocalTime.of(11, 0),
                        LocalTime.NOON,
                        1,
                        0,
                        false);
        when(preparation.prepare(quote, 2L))
                .thenReturn(
                        new DeliveryOrderPreparationService.Prepared(
                                null, price, window, legacy()));
        var presented = service.preview(draft);
        assertThat(presented.items()).hasSize(1);
        assertThat(presented.items().getFirst().productId()).isEqualTo(42L);
        assertThat(presented.items().getFirst().subtotal()).isEqualTo("100.00");
        String token = presented.token();
        var accepted =
                new DeliveryOrderCreationService.CreateRequest(
                        quote, 2L, "Customer", "9999999999", "12 Main Road", token);
        service.accept(accepted, price, legacy(), window);

        var verified = service.preview(draft, true);
        var verifiedRequest =
                new DeliveryOrderCreationService.CreateRequest(
                        quote, 2L, "Customer", "9999999999", "12 Main Road", verified.token());
        service.accept(verifiedRequest, price, legacy(), window, null, true);
        assertThatThrownBy(
                        () -> service.accept(verifiedRequest, price, legacy(), window, null, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("checkout sign-in changed");
        assertThatThrownBy(() -> service.accept(accepted, price, legacy(), window, null, true))
                .isInstanceOf(IllegalStateException.class);

        assertThatThrownBy(
                        () ->
                                service.accept(
                                        new DeliveryOrderCreationService.CreateRequest(
                                                quote,
                                                3L,
                                                "Customer",
                                                "9999999999",
                                                "12 Main Road",
                                                token),
                                        price,
                                        legacy(),
                                        window))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(
                        () ->
                                service.accept(
                                        new DeliveryOrderCreationService.CreateRequest(
                                                quote,
                                                2L,
                                                "Customer",
                                                "9999999999",
                                                "13 Main Road",
                                                token),
                                        price,
                                        legacy(),
                                        window))
                .isInstanceOf(IllegalStateException.class);
        var changedCart =
                new DeliveryCapacityService.QuoteRequest(
                        1L,
                        "Hazratganj",
                        "226001",
                        quote.serviceDate(),
                        List.of(new CreateOrderItemRequest(42L, 2, null)),
                        26.85,
                        80.94);
        assertThatThrownBy(
                        () ->
                                service.accept(
                                        new DeliveryOrderCreationService.CreateRequest(
                                                changedCart,
                                                2L,
                                                "Customer",
                                                "9999999999",
                                                "12 Main Road",
                                                token),
                                        price,
                                        legacy(),
                                        window))
                .isInstanceOf(IllegalStateException.class);
        var increased =
                new OrderCalculationResult(
                        price.items(),
                        amount,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        new BigDecimal("101.00"));
        assertThatThrownBy(() -> service.accept(accepted, increased, legacy(), window))
                .isInstanceOf(IllegalStateException.class);
        var later =
                new DeliveryAcceptedQuoteService(
                        flags,
                        preparation,
                        Clock.fixed(Instant.now(now).plusSeconds(301), ZoneOffset.UTC));
        ReflectionTestUtils.setField(
                later, "signingKey", "delivery-quote-test-signing-key-at-least-32-characters");
        assertThatThrownBy(() -> later.accept(accepted, price, legacy(), window))
                .isInstanceOf(IllegalStateException.class);
        var road =
                new ZoneLookupService.Offer(
                        1,
                        "Branch",
                        UUID.randomUUID(),
                        2,
                        BigDecimal.TEN,
                        BigDecimal.ZERO,
                        15,
                        650,
                        10,
                        true);
        when(preparation.prepare(quote, 2L))
                .thenReturn(
                        new DeliveryOrderPreparationService.Prepared(
                                null, price, window, legacy(), road));
        var routed =
                new DeliveryOrderCreationService.CreateRequest(
                        quote,
                        2L,
                        "Customer",
                        "9999999999",
                        "12 Main Road",
                        service.preview(draft).token());
        service.accept(routed, price, legacy(), window, road);
        var replacement =
                new ZoneLookupService.Offer(
                        1,
                        "Branch",
                        UUID.randomUUID(),
                        2,
                        BigDecimal.TEN,
                        BigDecimal.ZERO,
                        15,
                        650,
                        10,
                        true);
        assertThatThrownBy(() -> service.accept(routed, price, legacy(), window, replacement))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("changed");
    }

    @Test
    void routedQuoteExpiresBeforePreparationAndTravelWouldMissArrival() {
        flags.setDeliveryAcceptedQuote(true);
        flags.setDeliveryRiderHolds(true);
        flags.setDeliveryAddressBoundaries(true);
        var date = LocalDate.of(2026, 9, 28);
        var clock = Clock.fixed(date.atTime(10, 51).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        var capped = new DeliveryAcceptedQuoteService(flags, preparation, clock);
        ReflectionTestUtils.setField(
                capped, "signingKey", "delivery-quote-test-signing-key-at-least-32-characters");
        var quote =
                new DeliveryCapacityService.QuoteRequest(
                        1L,
                        "Hazratganj",
                        "226001",
                        date,
                        List.of(new CreateOrderItemRequest(42L, 1, null)),
                        26.85,
                        80.94);
        var request =
                new DeliveryOrderCreationService.CreateRequest(
                        quote, 2L, "Customer", "9999999999", "12 Main Road", null);
        var window =
                new DeliveryCapacityService.Window(
                        2L, 1L, date, LocalTime.of(11, 0), LocalTime.NOON, 1, 0, false);
        var route =
                new ZoneLookupService.Offer(
                        1L,
                        "Branch",
                        UUID.randomUUID(),
                        1,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        30,
                        20 * 60L,
                        45,
                        false);
        var amount = new BigDecimal("100.00");
        when(preparation.prepare(quote, 2L))
                .thenReturn(
                        new DeliveryOrderPreparationService.Prepared(
                                null,
                                new OrderCalculationResult(
                                        List.of(),
                                        amount,
                                        BigDecimal.ZERO,
                                        BigDecimal.ZERO,
                                        amount),
                                window,
                                legacy(),
                                route));
        assertThat(DeliveryCapacityService.latestPaymentAt(window, route))
                .isEqualTo(date.atTime(10, 55));
        assertThat(capped.preview(request).expiresAt())
                .isEqualTo(date.atTime(10, 55).toInstant(ZoneOffset.UTC).toString());

        // A hosted payment requires an initiation cutoff earlier than latest payment.
        var cutoff = date.atTime(10, 52);
        var prepared = preparation.prepare(quote, 2L);
        when(preparation.prepare(quote, 2L))
                .thenReturn(
                        new DeliveryOrderPreparationService.Prepared(
                                prepared.validated(),
                                prepared.price(),
                                prepared.window(),
                                prepared.economics(),
                                prepared.road(),
                                cutoff));
        var signed = capped.preview(request);
        assertThat(signed.expiresAt()).isEqualTo(cutoff.toInstant(ZoneOffset.UTC).toString());
        var afterCutoff =
                new DeliveryAcceptedQuoteService(
                        flags,
                        preparation,
                        Clock.fixed(cutoff.toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
        ReflectionTestUtils.setField(
                afterCutoff,
                "signingKey",
                "delivery-quote-test-signing-key-at-least-32-characters");
        assertThatThrownBy(() -> afterCutoff.preview(request))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("expired");
        var accepted =
                new DeliveryOrderCreationService.CreateRequest(
                        quote, 2L, "Customer", "9999999999", "12 Main Road", signed.token());
        assertThatThrownBy(
                        () ->
                                afterCutoff.accept(
                                        accepted, prepared.price(), legacy(), window, route))
                .isInstanceOf(IllegalStateException.class);
    }

    private static DeliveryEconomicsService.Assessment legacy() {
        var zero = BigDecimal.ZERO;
        return new DeliveryEconomicsService.Assessment(
                "legacy", zero, zero, zero, zero, zero, zero, zero, zero, zero, true, null);
    }

    @Test
    void disabledOrMissingSecretFailsClosed() {
        var quote =
                new DeliveryCapacityService.QuoteRequest(
                        1L,
                        "Hazratganj",
                        "226001",
                        LocalDate.of(2026, 9, 28),
                        List.of(new CreateOrderItemRequest(42L, 1, null)),
                        26.85,
                        80.94);
        var draft =
                new DeliveryOrderCreationService.CreateRequest(
                        quote, 2L, "Customer", "9999999999", "12 Main Road", null);
        assertThatThrownBy(() -> service.preview(draft)).isInstanceOf(IllegalStateException.class);
        flags.setDeliveryAcceptedQuote(true);
        flags.setDeliveryRiderHolds(true);
        flags.setDeliveryAddressBoundaries(true);
        var amount = new BigDecimal("100.00");
        when(preparation.prepare(quote, 2L))
                .thenReturn(
                        new DeliveryOrderPreparationService.Prepared(
                                null,
                                new OrderCalculationResult(
                                        List.of(),
                                        amount,
                                        BigDecimal.ZERO,
                                        BigDecimal.ZERO,
                                        amount),
                                new DeliveryCapacityService.Window(
                                        2L,
                                        1L,
                                        quote.serviceDate(),
                                        LocalTime.of(11, 0),
                                        LocalTime.NOON,
                                        1,
                                        0,
                                        false),
                                legacy()));
        assertThatThrownBy(() -> service.preview(draft))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("signing key");
    }
}
