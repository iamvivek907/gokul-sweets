package com.gokulsweets.restaurant.payment.controller;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.gokulsweets.restaurant.customer.identity.VerifiedOrderAccess;
import com.gokulsweets.restaurant.payment.dto.CreatePaymentRequest;
import com.gokulsweets.restaurant.payment.service.PaymentCheckoutService;

import jakarta.servlet.http.HttpServletRequest;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

class PaymentRevisionControllerTest {
    @Test
    void cachedClientCannotCreatePaymentWithoutReviewedRevision() {
        var checkout = mock(PaymentCheckoutService.class);
        var controller =
                new PaymentController(checkout, null, null, mock(VerifiedOrderAccess.class));
        var request = mock(HttpServletRequest.class);
        assertThatThrownBy(
                        () ->
                                controller.createPayment(
                                        new CreatePaymentRequest("ORDER", null), request))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Refresh checkout");
        verifyNoInteractions(checkout);
    }

    @Test
    void passesReviewedRevisionToLockedPaymentCreation() {
        var checkout = mock(PaymentCheckoutService.class);
        var controller =
                new PaymentController(checkout, null, null, mock(VerifiedOrderAccess.class));
        var revision = LocalDateTime.of(2026, 12, 15, 12, 0, 0);
        controller.createPayment(
                new CreatePaymentRequest("ORDER", null, revision), mock(HttpServletRequest.class));
        verify(checkout).initiatePayment("ORDER", null, revision);
    }
}
