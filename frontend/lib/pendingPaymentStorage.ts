import type {
    PaymentProviderType,
    PaymentStatus,
    PendingPaymentSession
} from "@/types/payment";

const STORAGE_KEY = "gokul-pending-payment";
const CHANGE_EVENT = "gokul-pending-payment-change";
const PROVIDERS: PaymentProviderType[] = ["RAZORPAY", "PAYTM", "PHONEPE"];
const STATUSES: PaymentStatus[] = [
    "PENDING",
    "PAID",
    "FAILED",
    "EXPIRED",
    "REFUND_PENDING",
    "REFUNDED",
    "REFUND_FAILED"
];

export function getPendingPaymentSnapshot(): string {
    if (typeof window === "undefined") return "";
    const raw=window.localStorage.getItem(STORAGE_KEY)??"";
    try{const generation=JSON.parse(raw)?.identityGeneration;if(generation!==undefined&&generation!==(window.localStorage.getItem("gokul-customer-identity-revision")??""))return "";}catch{/* Preserve legacy raw marker semantics. */}
    return raw;
}

export function getServerPendingPaymentSnapshot(): string {
    return "";
}

export function subscribeToPendingPayment(
    callback: () => void
): () => void {
    if (typeof window === "undefined") return () => {};

    const onStorage = (event: StorageEvent) => {
        if (event.key === STORAGE_KEY || event.key==="gokul-customer-identity-revision") callback();
    };
    window.addEventListener("storage", onStorage);
    window.addEventListener(CHANGE_EVENT, callback);
    window.addEventListener("gokul-customer-identity-changed",callback);

    return () => {
        window.removeEventListener("storage", onStorage);
        window.removeEventListener(CHANGE_EVENT, callback);
        window.removeEventListener("gokul-customer-identity-changed",callback);
    };
}

export function parsePendingPayment(
    value: string
): PendingPaymentSession | null {
    if (!value) return null;

    try {
        const parsed = JSON.parse(value) as Partial<PendingPaymentSession> & {identityGeneration?:string};
        if(typeof window!=="undefined" && parsed.identityGeneration!==undefined && parsed.identityGeneration!==(window.localStorage.getItem("gokul-customer-identity-revision")??""))return null;
        if (
            typeof parsed.paymentId !== "number"
            || typeof parsed.orderNumber !== "string"
            || !PROVIDERS.includes(parsed.provider as PaymentProviderType)
            || !STATUSES.includes(parsed.paymentStatus as PaymentStatus)
            || typeof parsed.amount !== "number"
            || typeof parsed.currency !== "string"
            || typeof parsed.expiresAt !== "string"
            || typeof parsed.cartFingerprint !== "string"
        ) {
            return null;
        }

        return {
            paymentId: parsed.paymentId,
            orderNumber: parsed.orderNumber,
            provider: parsed.provider as PaymentProviderType,
            paymentStatus: parsed.paymentStatus as PaymentStatus,
            amount: parsed.amount,
            currency: parsed.currency,
            providerPaymentId: parsed.providerPaymentId ?? null,
            providerOrderId: parsed.providerOrderId ?? null,
            paymentSessionId: parsed.paymentSessionId ?? null,
            paymentUrl: parsed.paymentUrl ?? null,
            checkoutKeyId: parsed.checkoutKeyId ?? null,
            expiresAt: parsed.expiresAt,
            cartFingerprint: parsed.cartFingerprint,
            cartRevision: typeof parsed.cartRevision==="string"?parsed.cartRevision:undefined,
            reviewedRevision: typeof parsed.reviewedRevision==="string"?parsed.reviewedRevision:undefined
        };
    } catch {
        return null;
    }
}

export function savePendingPayment(
    payment: PendingPaymentSession,
    generation?:string
): void {
    if (typeof window === "undefined") return;
    if (generation!==undefined && (window.localStorage.getItem("gokul-customer-identity-revision")??"")!==generation) return;
    window.localStorage.setItem(STORAGE_KEY, JSON.stringify({...payment, identityGeneration:generation??(window.localStorage.getItem("gokul-customer-identity-revision")??"")}));
    window.dispatchEvent(new Event(CHANGE_EVENT));
}

export function clearPendingPayment(generation?:string, orderNumber?:string, paymentId?:number): void {
    if (typeof window === "undefined") return;
    if (generation!==undefined && (!orderNumber || !isPendingPaymentCurrent(generation,orderNumber,paymentId))) return;
    window.localStorage.removeItem(STORAGE_KEY);
    window.dispatchEvent(new Event(CHANGE_EVENT));
}

/** A delayed payment response may not replace a different checkout or account. */
export function isPendingPaymentCurrent(generation: string, orderNumber: string, paymentId?: number): boolean {
    if ((window.localStorage.getItem("gokul-customer-identity-revision") ?? "") !== generation) return false;
    const pending = parsePendingPayment(getPendingPaymentSnapshot());
    return !pending || (pending.orderNumber === orderNumber && (paymentId === undefined || pending.paymentId === paymentId));
}
