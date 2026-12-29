import {subscribeCustomerIdentityChanges} from "@/lib/customerIdentityEvents";

/** A pre-checkout location lives only in this tab's running storefront. */
export type DeliveryLocationDraft = {
    owner: string | undefined;
    locality: string;
    postalCode: string;
    addressLine: string;
    point: {latitude: number; longitude: number};
    arrivalPreference?: {date: string; time: string; branchId: number};
    schedule?: {date: string; startsAt: string; windowId: number; branchId: number; fingerprint: string; label: string};
};

// Persist only the non-personal ordering method in this tab. Never persist an address,
// coordinates, customer identity, or a provisional reservation in browser storage.
const modeKey = "gokul-delivery-mode";
let draft: DeliveryLocationDraft | undefined;
let stopIdentityWatch: (() => void) | undefined;
const listeners = new Set<() => void>();

export function getDeliveryLocationDraft() {
    return draft;
}

export function hasDeliveryModePreference() {
    if (draft) return true;
    try {return typeof window !== "undefined" && sessionStorage.getItem(modeKey) === "delivery";}
    catch {return false;}
}

function watchIdentity() {
    if (typeof window !== "undefined" && !stopIdentityWatch) {
        stopIdentityWatch = subscribeCustomerIdentityChanges(
            () => setDeliveryLocationDraft(undefined), {revalidateOnResume: false});
    }
}

export function setDeliveryLocationDraft(value: DeliveryLocationDraft | undefined) {
    draft = value;
    try {
        if (value) sessionStorage.setItem(modeKey, "delivery");
        else sessionStorage.removeItem(modeKey);
    } catch { /* Storage denial must not prevent the in-memory journey. */ }
    watchIdentity();
    listeners.forEach(listener => listener());
}

export function hasDeliveryLocationDraft() {
    return draft !== undefined;
}

export function subscribeDeliveryLocationDraft(listener: () => void) {
    watchIdentity();
    listeners.add(listener);
    return () => {listeners.delete(listener);};
}

/** Only an explicit, server-confirmed sign-in in the active guest checkout may claim its draft. */
export function verifiedGuestDeliveryDraft(previous: DeliveryLocationDraft | undefined, observedOwner: string | null | undefined, verifiedOwner: string | undefined): DeliveryLocationDraft | undefined {
    if (observedOwner !== undefined || !verifiedOwner || !previous || previous.owner !== undefined) return undefined;
    return {...previous, owner: verifiedOwner, schedule: undefined};
}
