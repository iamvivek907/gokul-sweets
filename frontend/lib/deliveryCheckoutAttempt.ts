import type {DeliveryOrderDraft} from "@/services/deliveryCheckoutApi";

const storageKey = "gokul-delivery-checkout-attempt";
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

export interface DeliveryCheckoutAttempt {
    idempotencyKey: string;
    releaseKey: string;
    branchId: number;
    cartFingerprint: string;
    draftDigest: string;
}

export async function deliveryDraftDigest(draft: DeliveryOrderDraft): Promise<string> {
    const bytes = new TextEncoder().encode(JSON.stringify(draft));
    const digest = await crypto.subtle.digest("SHA-256", bytes);
    return Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, "0")).join("");
}

export function readDeliveryCheckoutAttempt(): DeliveryCheckoutAttempt | null {
    try {
        const saved = JSON.parse(sessionStorage.getItem(storageKey) ?? "null") as DeliveryCheckoutAttempt | null;
        return saved && uuid.test(saved.idempotencyKey) && uuid.test(saved.releaseKey)
            && Number.isSafeInteger(saved.branchId) && saved.branchId > 0
            && typeof saved.cartFingerprint === "string" && /^[0-9a-f]{64}$/.test(saved.draftDigest)
            ? saved : null;
    } catch {
        return null;
    }
}

export function saveDeliveryCheckoutAttempt(attempt: DeliveryCheckoutAttempt): void {
    try { sessionStorage.setItem(storageKey, JSON.stringify(attempt)); } catch { /* use in-memory retry */ }
}

export function clearDeliveryCheckoutAttempt(key?: string): void {
    try {
        if (!key || readDeliveryCheckoutAttempt()?.idempotencyKey === key) sessionStorage.removeItem(storageKey);
    } catch { /* storage is optional */ }
}
