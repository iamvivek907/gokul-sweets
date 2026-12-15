export interface PendingOrderSession {
    orderId: number;
    orderNumber: string;
    orderStatus: string;

    branchId: number;
    pickupSlotId: number | null;
    fulfillmentType?: "PICKUP" | "DELIVERY";

    totalAmount: number;
    offerRecheckRequired?: boolean;
    priceReviewRequired?: boolean;
    reservationRecheckRequired?: boolean;

    reservationExpiresAt: string;

    createdAt: string;

    cartFingerprint: string;
    cartRevision?: string;
    reviewedRevision?: string;
}
