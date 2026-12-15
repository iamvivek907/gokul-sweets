package com.gokulsweets.restaurant.rebate.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Immutable applied rebate response data contract.
 *
 * @param orderNumber the order number
 * @param rebateCode the rebate code
 * @param rebateName the rebate name
 * @param rebateAmount the rebate amount
 * @param amountBeforeRebate the amount before rebate
 * @param totalAmount the total amount
 * @param paymentFee the payment fee
 * @param paymentFeeTax the payment fee tax
 * @param paymentFeeRate the payment fee rate
 * @param updatedAt revision of the resulting reservation
 */
public record AppliedRebateResponse(
        String orderNumber,
        String rebateCode,
        String rebateName,
        BigDecimal rebateAmount,
        BigDecimal amountBeforeRebate,
        BigDecimal totalAmount,
        BigDecimal paymentFee,
        BigDecimal paymentFeeTax,
        BigDecimal paymentFeeRate,
        LocalDateTime updatedAt) {

    /**
     * Creates a applied rebate response instance.
     *
     * @param orderNumber the order number
     * @param rebateCode the rebate code
     * @param rebateName the rebate name
     * @param rebateAmount the rebate amount
     * @param amountBeforeRebate the amount before rebate
     * @param totalAmount the total amount
     */
    public AppliedRebateResponse(
            String orderNumber,
            String rebateCode,
            String rebateName,
            BigDecimal rebateAmount,
            BigDecimal amountBeforeRebate,
            BigDecimal totalAmount) {
        this(
                orderNumber,
                rebateCode,
                rebateName,
                rebateAmount,
                amountBeforeRebate,
                totalAmount,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                null);
    }

    /** Compatibility constructor for callers not carrying a checkout revision. */
    public AppliedRebateResponse(
            String orderNumber,
            String rebateCode,
            String rebateName,
            BigDecimal rebateAmount,
            BigDecimal amountBeforeRebate,
            BigDecimal totalAmount,
            BigDecimal paymentFee,
            BigDecimal paymentFeeTax,
            BigDecimal paymentFeeRate) {
        this(
                orderNumber,
                rebateCode,
                rebateName,
                rebateAmount,
                amountBeforeRebate,
                totalAmount,
                paymentFee,
                paymentFeeTax,
                paymentFeeRate,
                null);
    }
}
