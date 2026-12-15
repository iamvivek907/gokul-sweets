package com.gokulsweets.restaurant.delivery;

import static org.mockito.Mockito.*;

import com.gokulsweets.restaurant.customer.notification.CustomerNotificationInbox;
import com.gokulsweets.restaurant.inventory.service.OrderInventoryLifecycleService;
import com.gokulsweets.restaurant.loyalty.LoyaltyService;

import org.junit.jupiter.api.Test;

class DeliveryCompletionEffectsTest {
    @Test
    void locksTripBeforeFulfillingInventoryAndCompletingStop() {
        var inventory = mock(OrderInventoryLifecycleService.class);
        var loyalty = mock(LoyaltyService.class);
        var notifications = mock(CustomerNotificationInbox.class);
        var pilot = mock(DeliveryDispatchPilotService.class);
        new DeliveryCompletionEffects(inventory, loyalty, notifications, pilot)
                .finish(42, "ORDER-42", "RIDER:7");
        var ordered = inOrder(pilot, inventory, loyalty, notifications);
        ordered.verify(pilot).lockTripForCompletion(42);
        ordered.verify(inventory).fulfilOrderInventory("ORDER-42", "RIDER:7");
        ordered.verify(loyalty).reconcile(42);
        ordered.verify(notifications).orderReady(42L);
        ordered.verify(pilot).recordTransition(42, "DELIVERED");
        ordered.verifyNoMoreInteractions();
    }
}
