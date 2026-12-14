import type {CreateOrderRequest} from "@/types/order";
import {readDeliveryCheckoutAttempt} from "@/lib/deliveryCheckoutAttempt";
import {getPendingOrderSnapshot, parsePendingOrder} from "@/lib/pendingOrderStorage";

export const mobilePickupAttemptKey = "gokul-mobile-order-attempt";

export type PickupAttempt = {offerCode?: string | null; request: CreateOrderRequest;
    key: string; cart: string; branch: string; pickup: string; expected: number};

/** Reads the same recovery record from compact and desktop pickup checkout. */
export function readPickupAttempt(): PickupAttempt | null {
    try {
        const value = JSON.parse(sessionStorage.getItem(mobilePickupAttemptKey) ?? "null") as PickupAttempt | null;
        return value?.key && value.request && typeof value.expected === "number" ? value : null;
    } catch {return null;}
}

/** Blocks a new route from submitting while the browser must recover an existing checkout. */
export function checkoutConflict(mode: "pickup" | "delivery"): string | null {
    if (parsePendingOrder(getPendingOrderSnapshot())) {
        return "Resume the payment already in progress before placing another order.";
    }
    if (mode === "pickup" && readDeliveryCheckoutAttempt()) {
        return "Check or release your previous delivery reservation before starting a pickup order.";
    }
    if (mode === "delivery" && sessionStorage.getItem(mobilePickupAttemptKey)) {
        return "Return to pickup and check your previous checkout before starting a delivery order.";
    }
    return null;
}
