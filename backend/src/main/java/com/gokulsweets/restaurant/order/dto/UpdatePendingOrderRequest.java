package com.gokulsweets.restaurant.order.dto;

import com.gokulsweets.restaurant.order.enums.PickupType;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Immutable update pending order request data contract.
 *
 * @param pickupSlotId the pickup slot id
 * @param pickupType the pickup type
 * @param items the items
 * @param quoteToken the quote token
 * @param expectedUpdatedAt the last observed server revision (optional for older clients)
 */
public record UpdatePendingOrderRequest(
        @NotNull(message = "Pickup slot ID is required.") Long pickupSlotId,
        @NotNull(message = "Pickup type is required.") PickupType pickupType,
        @NotEmpty(message = "At least one order item is required.")
                List<@Valid CreateOrderItemRequest> items,
        String quoteToken,
        LocalDateTime expectedUpdatedAt) {

    /**
     * Creates a update pending order request instance.
     *
     * @param pickupSlotId the pickup slot id
     * @param pickupType the pickup type
     * @param items the items
     */
    public UpdatePendingOrderRequest(
            Long pickupSlotId, PickupType pickupType, List<CreateOrderItemRequest> items) {
        this(pickupSlotId, pickupType, items, null, null);
    }

    /** Compatibility constructor for existing clients and tests. */
    public UpdatePendingOrderRequest(
            Long pickupSlotId,
            PickupType pickupType,
            List<CreateOrderItemRequest> items,
            String quoteToken) {
        this(pickupSlotId, pickupType, items, quoteToken, null);
    }
}
