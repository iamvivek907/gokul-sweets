package com.gokulsweets.restaurant.payment.dto;

import com.gokulsweets.restaurant.payment.enums.PaymentProviderType;

import jakarta.validation.constraints.NotBlank;

import java.time.LocalDateTime;

/**
 * Immutable create payment request data contract.
 *
 * @param orderNumber the order number
 * @param provider the provider
 * @param expectedUpdatedAt the revision last reviewed by the customer (required to create a payment
 *     via HTTP)
 */
public record CreatePaymentRequest(
        @NotBlank(message = "Order number is required.")
                String orderNumber, /* Null deliberately selects payment.default-provider. */
        PaymentProviderType provider,
        LocalDateTime expectedUpdatedAt) {
    /** Compatibility constructor. */
    public CreatePaymentRequest(String orderNumber, PaymentProviderType provider) {
        this(orderNumber, provider, null);
    }
}
