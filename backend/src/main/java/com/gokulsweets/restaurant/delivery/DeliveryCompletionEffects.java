package com.gokulsweets.restaurant.delivery;

import com.gokulsweets.restaurant.customer.notification.CustomerNotificationInbox;
import com.gokulsweets.restaurant.inventory.service.OrderInventoryLifecycleService;
import com.gokulsweets.restaurant.loyalty.LoyaltyService;
import com.gokulsweets.restaurant.observability.MethodTiming;

import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Shared terminal side effects for an order whose delivery transition won under its order lock. */
@Service
@RequiredArgsConstructor
public class DeliveryCompletionEffects {
    private final OrderInventoryLifecycleService inventory;
    private final LoyaltyService loyalty;
    private final CustomerNotificationInbox notifications;
    private final DeliveryDispatchPilotService dispatch;

    /** Finalizes all business effects in the caller's existing transaction. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void finish(long orderId, String orderNumber, String actor) {
        final long started =
                MethodTiming.start(DeliveryCompletionEffects.class, "finish(long,String,String)");
        try {
            dispatch.lockTripForCompletion(orderId);
            inventory.fulfilOrderInventory(orderNumber, actor);
            loyalty.reconcile(orderId);
            notifications.orderReady(orderId);
            dispatch.recordTransition(orderId, "DELIVERED");
        } finally {
            MethodTiming.finish(
                    started, DeliveryCompletionEffects.class, "finish(long,String,String)");
        }
    }
}
