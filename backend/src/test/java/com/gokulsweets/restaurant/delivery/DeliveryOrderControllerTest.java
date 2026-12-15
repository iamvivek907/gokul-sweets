package com.gokulsweets.restaurant.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.gokulsweets.restaurant.config.EnhancementProperties;
import com.gokulsweets.restaurant.customer.identity.TrustedCheckoutIdentity;
import com.gokulsweets.restaurant.order.enums.OrderStatus;
import com.gokulsweets.restaurant.order.service.CheckoutReservationExpiryProcessor;

import jakarta.servlet.http.HttpServletRequest;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.UUID;

class DeliveryOrderControllerTest {
    @Test
    void requiresAllCheckoutFlagsAndPreservesIdempotencyAndTrustedIdentity() {
        var flags = new EnhancementProperties();
        var service = mock(DeliveryOrderCreationService.class);
        var identity = mock(TrustedCheckoutIdentity.class);
        var servletRequest = mock(HttpServletRequest.class);
        var expiry = mock(CheckoutReservationExpiryProcessor.class);
        var controller = new DeliveryOrderController(flags, service, identity, expiry);
        var releaseKey = UUID.randomUUID();
        var release =
                controller.abandon(
                        "GKS-ORDER", new DeliveryOrderController.AbandonRequest(releaseKey));
        assertThat(release.getStatusCode().value()).isEqualTo(204);
        assertThat(release.getHeaders().getCacheControl()).contains("no-store");
        verify(expiry).abandonDeliveryReservation("GKS-ORDER", releaseKey);
        assertThat(controller.create("key", null, servletRequest).getStatusCode().value())
                .isEqualTo(404);
        flags.setDeliveryCheckout(true);
        flags.setDeliveryAcceptedQuote(true);
        flags.setDeliveryRiderHolds(true);
        assertThat(controller.create("key", null, servletRequest).getStatusCode().value())
                .isEqualTo(404);
        verifyNoInteractions(service, identity);

        flags.setDeliveryAddressBoundaries(true);
        assertThat(controller.create("key", null, servletRequest).getStatusCode().value())
                .isEqualTo(404);
        flags.setDeliveryCapacity(true);
        flags.setDeliveryZones(true);
        flags.setDeliveryLocalityCheck(true);
        flags.setCustomerConsentControls(true);
        flags.setCustomerOtpIdentity(true);
        var created =
                new DeliveryOrderCreationService.Created(
                        1L,
                        "GKS-ORDER",
                        2L,
                        3L,
                        OrderStatus.PENDING_PAYMENT,
                        BigDecimal.ONE,
                        LocalDateTime.of(2026, 9, 27, 20, 0),
                        LocalDateTime.of(2026, 9, 27, 19, 45),
                        false,
                        null,
                        LocalDateTime.of(2026, 9, 27, 19, 45));
        when(identity.token(servletRequest)).thenReturn("trusted-token");
        when(service.create(null, "key", "trusted-token")).thenReturn(created);
        var response = controller.create("key", null, servletRequest);
        assertThat(response.getStatusCode().value()).isEqualTo(201);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        assertThat(response.getBody()).isEqualTo(created);
        verify(service).create(null, "key", "trusted-token");
    }
}
