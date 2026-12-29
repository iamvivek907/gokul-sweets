import {apiClient} from "@/services/apiClient";
import type {CreateOrderItemRequest, OrderStatus} from "@/types/order";

import type {PaymentStatus} from "@/types/payment";

export interface DeliveryCartCheck {
    branchId: number;
    locality: string;
    postalCode: string;
    serviceDate: string;
    preferredArrival?: string;
    latitude: number;
    longitude: number;
    items: CreateOrderItemRequest[];
}

export interface DeliveryOrderDraft {
    quote: DeliveryCartCheck;
    windowId: number;
    customerName: string;
    customerPhone: string;
    addressLine: string;
    acceptedQuoteToken?: string;
    reservationReleaseKey?: string;
    attemptProof?: string;
}

export interface DeliveryAcceptedQuote {
    windowId: number;
    serviceDate: string;
    startsAt: string;
    endsAt: string;
    earliestArrivalAt?: string | null;
    items: {productId?: number; subtotal?: string; productName: string; unitPrice: string; taxRate: string; taxAmount: string; totalAmount: string}[];
    subtotal: string;
    taxAmount: string;
    priorityCharge: string;
    deliveryFee: string;
    paymentFee?: string;
    paymentFeeTax?: string;
    paymentFeeRate?: string;
    totalAmount: string;
    currency: string;
    expiresAt: string;
    token: string;
    attempt?: {idempotencyKey: string; releaseKey: string; proof: string};
}

export interface CreatedDeliveryOrder {
    id: number;
    orderNumber: string;
    branchId: number;
    windowId: number;
    orderStatus: OrderStatus;
    totalAmount: number;
    reservationExpiresAt: string;
    reservationExpired?: boolean;
    paymentStatus?: PaymentStatus | null;
    createdAt: string;
    updatedAt?: string;
}

export function previewDeliveryPrice(request: DeliveryOrderDraft): Promise<DeliveryAcceptedQuote> {
    return apiClient<DeliveryAcceptedQuote>("/api/storefront/delivery/accepted-quote", {
        method: "POST", body: JSON.stringify(request), credentials: "include"
    });
}

export function createDeliveryOrder(request: DeliveryOrderDraft, idempotencyKey: string): Promise<CreatedDeliveryOrder> {
    return apiClient<CreatedDeliveryOrder>("/api/storefront/delivery/orders", {
        method: "POST", headers: {"Idempotency-Key": idempotencyKey},
        body: JSON.stringify(request), credentials: "include"
    });
}

export function abandonDeliveryOrder(orderNumber: string, reservationReleaseKey: string): Promise<void> {
    return apiClient<void>(`/api/storefront/delivery/orders/${encodeURIComponent(orderNumber)}/abandon`, {
        method: "POST", body: JSON.stringify({reservationReleaseKey}), credentials: "omit",
        keepalive: true, signal: AbortSignal.timeout(5000)
    });
}

export function recoverDeliveryOrder(idempotencyKey: string, reservationReleaseKey: string): Promise<CreatedDeliveryOrder | undefined> {
    return apiClient<CreatedDeliveryOrder | undefined>("/api/storefront/delivery/orders/recover", {
        method: "POST", headers: {"Idempotency-Key": idempotencyKey},
        body: JSON.stringify({reservationReleaseKey}), credentials: "include", signal: AbortSignal.timeout(8000)
    });
}

export function retireDeliveryOrder(idempotencyKey: string, reservationReleaseKey: string, attemptProof: string): Promise<void> {
    return apiClient<void>("/api/storefront/delivery/orders/retire", {
        method: "POST", headers: {"Idempotency-Key": idempotencyKey},
        body: JSON.stringify({reservationReleaseKey, attemptProof}), credentials: "include", signal: AbortSignal.timeout(8000)
    });
}
