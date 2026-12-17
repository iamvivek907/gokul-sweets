import type {CustomerOrderResponse} from "@/types/order";

const statusRank: Readonly<Record<string, number>> = {
    PENDING_PAYMENT: 0, CONFIRMED: 1, PREPARING: 2,
    READY_FOR_DELIVERY: 3, OUT_FOR_DELIVERY: 4, DELIVERED: 5,
};

export function deliveryTimeline(order: Pick<CustomerOrderResponse, "orderStatus" | "paymentStatus" | "branchAcceptanceStatus">) {
    const rank = statusRank[order.orderStatus] ?? -1;
    // Progress in the order is authoritative even if a later payment attempt is visible.
    const paid = rank >= 1 || order.paymentStatus === "PAID";
    const accepted = rank >= 2 || (rank >= 1 && order.branchAcceptanceStatus === "ACCEPTED");
    return [
        {label: "Payment confirmed", complete: paid},
        {label: "Branch accepted", complete: accepted},
        {label: "Ready for collection", complete: rank >= 3},
        {label: "Collected by rider", complete: rank >= 4},
        {label: "Delivered", complete: rank >= 5},
    ];
}

/** Network or notification refresh cannot roll a delivery back to an earlier stage. */
export function preservesDeliveryProgress(previous: CustomerOrderResponse, incoming: CustomerOrderResponse): boolean {
    if (previous.fulfillmentType !== "DELIVERY" || incoming.fulfillmentType !== "DELIVERY") return true;
    if (previous.orderStatus === "DELIVERED") return incoming.orderStatus === "DELIVERED";
    if (previous.orderStatus === "CANCELLED") return incoming.orderStatus === "CANCELLED";
    const previousReturn = previous.deliveryReturnRevision ?? 0;
    const incomingReturn = incoming.deliveryReturnRevision ?? 0;
    if (previousReturn !== incomingReturn) return incomingReturn > previousReturn;
    const oldRank = statusRank[previous.orderStatus];
    const newRank = statusRank[incoming.orderStatus];
    if (oldRank === undefined || newRank === undefined) return true;
    if (newRank < oldRank) return false;
    if (newRank === oldRank) {
        const previousProgress = deliveryTimeline(previous);
        const incomingProgress = deliveryTimeline(incoming);
        return previousProgress.every((step, index) => !step.complete || incomingProgress[index].complete);
    }
    return true;
}
