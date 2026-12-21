/** A pre-checkout location lives only in this tab's running storefront. */
export type DeliveryLocationDraft = {
    owner: string | undefined;
    locality: string;
    postalCode: string;
    addressLine: string;
    point: {latitude: number; longitude: number};
};

let draft: DeliveryLocationDraft | undefined;
const listeners = new Set<() => void>();

export function getDeliveryLocationDraft() {
    return draft;
}

export function setDeliveryLocationDraft(value: DeliveryLocationDraft | undefined) {
    draft = value;
    listeners.forEach(listener => listener());
}

export function hasDeliveryLocationDraft() {
    return draft !== undefined;
}

export function subscribeDeliveryLocationDraft(listener: () => void) {
    listeners.add(listener);
    return () => {listeners.delete(listener);};
}
