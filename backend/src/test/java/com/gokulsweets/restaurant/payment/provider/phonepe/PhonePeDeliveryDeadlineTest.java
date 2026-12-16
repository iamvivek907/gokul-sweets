package com.gokulsweets.restaurant.payment.provider.phonepe;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.gokulsweets.restaurant.config.EnvironmentIsolationGuard;
import com.gokulsweets.restaurant.order.entity.Order;
import com.gokulsweets.restaurant.order.enums.FulfillmentType;
import com.gokulsweets.restaurant.payment.entity.Payment;

import org.junit.jupiter.api.Test;

import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

class PhonePeDeliveryDeadlineTest {
    private static final String MERCHANT = "DEV-payment-1";
    private static final String REDIRECT = "https://dev.example.test/checkout/payment/ORDER-1";
    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    @Test
    void deliveryUsesEarlierOfReservationAndPaymentDeadline() {
        var client = mock(PhonePeClient.class);
        var guard = mock(EnvironmentIsolationGuard.class);
        when(guard.phonePeMerchantOrderId(1L)).thenReturn(MERCHANT);
        var provider = new PhonePePaymentProvider(client, properties(), guard);
        var order = new Order();
        order.setOrderNumber("ORDER-1");
        order.setFulfillmentType(FulfillmentType.DELIVERY);
        var payment = new Payment();
        payment.setId(1L);
        payment.setAmount(new BigDecimal("100.00"));
        var earlier = LocalDateTime.of(2027, 1, 1, 11, 0);
        var later = earlier.plusMinutes(7);
        var gatewayResponse =
                new PhonePeClient.CreatePaymentResponse(
                        "gateway-order",
                        MERCHANT,
                        "PENDING",
                        "https://gateway.example.test/pay",
                        null,
                        null);
        when(client.createPayment(
                        MERCHANT, payment.getAmount(), REDIRECT, earlier.atZone(IST).toInstant()))
                .thenReturn(gatewayResponse);

        order.setReservationExpiresAt(earlier);
        payment.setExpiresAt(later);
        provider.createPayment(order, payment);

        order.setReservationExpiresAt(later);
        payment.setExpiresAt(earlier);
        provider.createPayment(order, payment);

        verify(client, times(2))
                .createPayment(
                        MERCHANT, payment.getAmount(), REDIRECT, earlier.atZone(IST).toInstant());
        verify(client, never()).createPayment(MERCHANT, payment.getAmount(), REDIRECT);
    }

    @Test
    void insufficientTimeIsRejectedBeforeCallingPhonePe() {
        var client = new PhonePeClient(properties(), new ObjectMapper());
        var deadline = Instant.now().plusSeconds(PhonePeClient.MIN_EXPIRY_SECONDS);
        assertThatThrownBy(() -> client.createPayment(MERCHANT, BigDecimal.TEN, REDIRECT, deadline))
                .isInstanceOf(PhonePeClient.CheckoutDeadlineException.class);
    }

    private static PhonePeProperties properties() {
        var properties = new PhonePeProperties();
        properties.setClientId("test");
        properties.setClientSecret("test");
        properties.setClientVersion("1");
        properties.setRedirectUrl("https://dev.example.test/checkout");
        return properties;
    }
}
