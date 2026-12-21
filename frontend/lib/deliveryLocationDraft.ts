import {subscribeCustomerIdentityChanges} from "@/lib/customerIdentityEvents";

/** A pre-checkout location lives only in this tab's running storefront. */
export type DeliveryLocationDraft = {
    owner: string | undefined;
    locality: string;
    postalCode: string;
    addressLine: string;
    point: {latitude: number; longitude: number};
    schedule?: {date: string; windowId: number; branchId: number; fingerprint: string; label: string};
};

let draft: DeliveryLocationDraft | undefined;
let stopIdentityWatch: (() => void) | undefined;
const listeners = new Set<() => void>();

export function getDeliveryLocationDraft() {
    return draft;
}

export function setDeliveryLocationDraft(value: DeliveryLocationDraft | undefined) {
    draft = value;
    if (value && !stopIdentityWatch) {
        stopIdentityWatch = subscribeCustomerIdentityChanges(
            () => setDeliveryLocationDraft(undefined), {revalidateOnResume: false});
    } else if (!value && stopIdentityWatch) {
        stopIdentityWatch();
        stopIdentityWatch = undefined;
    }
    listeners.forEach(listener => listener());
}

export function hasDeliveryLocationDraft() {
    return draft !== undefined;
}

export function subscribeDeliveryLocationDraft(listener: () => void) {
    listeners.add(listener);
    return () => {listeners.delete(listener);};
}
