package com.gokulsweets.restaurant.loyalty;

import com.gokulsweets.restaurant.observability.MethodTiming;
import com.gokulsweets.restaurant.order.enums.OrderStatus;
import com.gokulsweets.restaurant.order.repository.OrderRepository;
import com.gokulsweets.restaurant.payment.repository.PaymentRepository;
import com.gokulsweets.restaurant.rebate.RebateApplicationService;
import com.gokulsweets.restaurant.rebate.dto.AppliedRebateResponse;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/** Coordinates loyalty checkout operations. */
@Service
@RequiredArgsConstructor
public class LoyaltyCheckoutService {

    private final OrderRepository orders;

    private final PaymentRepository payments;

    private final LoyaltyService loyalty;

    private final RebateApplicationService rebates;

    /**
     * Immutable checkout data contract.
     *
     * @param rewards the rewards
     * @param rewardCode the reward code
     * @param coins the coins
     * @param rewardDiscount the reward discount
     * @param offer the offer
     */
    public record Checkout(
            LoyaltyService.Wallet rewards,
            String rewardCode,
            int coins,
            java.math.BigDecimal rewardDiscount,
            AppliedRebateResponse offer) {}

    /**
     * Returns read information for loyalty checkout.
     *
     * @param number the number supplied to this method
     * @return the {@code Checkout} result
     */
    @Transactional
    public Checkout read(String number) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(LoyaltyCheckoutService.class, "read(String)");
        try {
            var order = orders.findForUpdate(number).orElseThrow();
            return new Checkout(
                    loyalty.orderWallet(order),
                    order.getLoyaltyRewardCode(),
                    order.getLoyaltyCoins(),
                    order.getLoyaltyDiscount(),
                    null);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos, LoyaltyCheckoutService.class, "read(String)");
        }
    }

    /** Validates the reviewed order before reserving or releasing reward coins. */
    @Transactional
    public Checkout selectReviewed(
            String number, String code, String policyVersion, LocalDateTime revision) {
        final long started =
                MethodTiming.start(
                        LoyaltyCheckoutService.class,
                        "selectReviewed(String,String,String,LocalDateTime)");
        try {
            var order = orders.findForUpdate(number).orElseThrow();
            if (revision != null && !revision.equals(order.getUpdatedAt()))
                throw new IllegalStateException(
                        "Your reservation changed. Review the current order before changing"
                                + " rewards.");
            return select(number, code, policyVersion);
        } finally {
            MethodTiming.finish(
                    started,
                    LoyaltyCheckoutService.class,
                    "selectReviewed(String,String,String,LocalDateTime)");
        }
    }

    /**
     * Returns select information for loyalty checkout.
     *
     * @param number the number supplied to this method
     * @param code the code supplied to this method
     * @param policyVersion the policy version supplied to this method
     * @return the {@code Checkout} result
     * @throws IllegalStateException when the method rejects the request with {@code Rewards are
     *     currently unavailable.}; {@code Rewards cannot change after payment starts.}
     */
    @Transactional
    public Checkout select(String number, String code, String policyVersion) {
        final long __gokulMethodStartedNanos =
                MethodTiming.start(LoyaltyCheckoutService.class, "select(String,String,String)");
        try {
            var order = orders.findForUpdate(number).orElseThrow();
            if (order.getOrderStatus() != OrderStatus.PENDING_PAYMENT
                    || payments.existsByOrderId(order.getId()))
                throw new IllegalStateException("Rewards cannot change after payment starts.");
            if (!loyalty.enabled())
                throw new IllegalStateException("Rewards are currently unavailable.");
            if (code != null && !code.isBlank()) loyalty.verifyPolicy(policyVersion);
            String manualCode = order.isRebateManualSelection() ? order.getRebateCode() : null;
            loyalty.remove(order);
            rebates.remove(number);
            loyalty.reserve(order, code);
            orders.saveAndFlush(order);
            var offer = rebates.reapplyManualOrBest(number, manualCode);
            return new Checkout(
                    loyalty.orderWallet(order),
                    order.getLoyaltyRewardCode(),
                    order.getLoyaltyCoins(),
                    order.getLoyaltyDiscount(),
                    offer);
        } finally {
            MethodTiming.finish(
                    __gokulMethodStartedNanos,
                    LoyaltyCheckoutService.class,
                    "select(String,String,String)");
        }
    }
}
