import type {DeliveryOrderDraft} from "@/services/deliveryCheckoutApi";

const storageKey = "gokul-delivery-checkout-attempts";
const scopeSaltKey = "gokul-delivery-checkout-scope-salt";
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

export interface DeliveryCheckoutAttempt {
    idempotencyKey: string;
    releaseKey: string;
    proof: string;
    accountScope: string;
    cartFingerprint: string;
    cartRevision?: string;
    draftDigest: string;
    identityGeneration?: string;
}

async function digest(value: string): Promise<string> {
    const bytes = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
    return Array.from(new Uint8Array(bytes), byte => byte.toString(16).padStart(2, "0")).join("");
}

export function deliveryDraftDigest(draft: DeliveryOrderDraft): Promise<string> {
    return digest(JSON.stringify(draft));
}

export async function deliveryAccountScope(phone?: string): Promise<string> {
    const normalized = phone?.replace(/\D/g, "").slice(-10);
    if (!normalized) return "guest";
    let salt = "session";
    try {
        salt = sessionStorage.getItem(scopeSaltKey) ?? crypto.randomUUID();
        sessionStorage.setItem(scopeSaltKey, salt);
    } catch { /* fallback keeps the account scoped in memory */ }
    return digest(`${salt}:${normalized}`);
}

function readAttempts(): DeliveryCheckoutAttempt[] {
    try {
        const saved: unknown = JSON.parse(sessionStorage.getItem(storageKey) ?? "[]");
        if (!Array.isArray(saved)) return [];
        let generation="";
        try{generation=localStorage.getItem("gokul-customer-identity-revision")??"";}catch{/* Unavailable local storage. */}
        return saved.filter(attempt => attempt && (attempt.identityGeneration===undefined||attempt.identityGeneration===generation) && uuid.test(attempt.idempotencyKey)
            && uuid.test(attempt.releaseKey) && typeof attempt.proof === "string"
            && typeof attempt.accountScope === "string"
            && typeof attempt.cartFingerprint === "string" && /^[0-9a-f]{64}$/.test(attempt.draftDigest));
    } catch {
        return [];
    }
}

/** An anonymous visitor can discover a previous attempt, but only matching scopes may retry it. */
export function readDeliveryCheckoutAttempt(accountScope?: string): DeliveryCheckoutAttempt | null {
    return readAttempts().find(attempt => accountScope === undefined || attempt.accountScope === accountScope) ?? null;
}

export function saveDeliveryCheckoutAttempt(attempt: DeliveryCheckoutAttempt): void {
    try {
        const retained = readAttempts().filter(saved => saved.accountScope !== attempt.accountScope);
        let identityGeneration="";
        try{identityGeneration=localStorage.getItem("gokul-customer-identity-revision")??"";}catch{/* Unavailable local storage. */}
        sessionStorage.setItem(storageKey, JSON.stringify([{...attempt,identityGeneration}, ...retained].slice(0, 8)));
    } catch { /* use in-memory retry */ }
}

export function clearDeliveryCheckoutAttempt(key: string): void {
    try {
        sessionStorage.setItem(storageKey, JSON.stringify(readAttempts().filter(attempt => attempt.idempotencyKey !== key)));
    } catch { /* storage is optional */ }
}
