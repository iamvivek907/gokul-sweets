import type {StorefrontFeatures} from "@/hooks/useStorefrontFeatures";
import type {DeliveryLocationDraft} from "./deliveryLocationDraft";

/** The modern fulfilment selector only runs where the complete delivery checkout is enabled. */
export function modernDeliveryEnabled(features: StorefrontFeatures | null | undefined): boolean {
    return Boolean((features?.futuristicStorefrontV2 || features?.checkoutExperienceV2)
        && features?.deliveryLocalityCheck && features.deliveryAddressBoundaries && features.deliveryCheckout);
}
export function storefrontFulfilment(features: StorefrontFeatures | null | undefined, draft: DeliveryLocationDraft | undefined, preferred = false) {
    return modernDeliveryEnabled(features) && (draft || preferred) ? "delivery" : "pickup";
}

/** A saved pin is already explicitly confirmed; invalid/absent pins must be selected again. */
export function savedDeliveryPoint(address: {latitude?: number | null; longitude?: number | null}) {
    const {latitude, longitude} = address;
    return typeof latitude === "number" && typeof longitude === "number" && Number.isFinite(latitude)
        && Number.isFinite(longitude) && Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180
        ? {latitude, longitude} : null;
}

/** A provisional arrival window must not be displayed as selected once it starts in IST. */
export function deliveryScheduleIsFuture(schedule: DeliveryLocationDraft["schedule"], now: number): boolean {
    if (!schedule || !now || !/^\d{4}-\d{2}-\d{2}$/.test(schedule.date)
        || !/^\d{2}:\d{2}(:\d{2})?$/.test(schedule.startsAt)) return false;
    const start = Date.parse(schedule.date + "T" + schedule.startsAt + "+05:30");
    return Number.isFinite(start) && start > now;
}

/** Every cart entry follows the same modern fulfilment preference. Legacy routes stay unchanged. */
export function storefrontCartHref(features: StorefrontFeatures | null | undefined, draft: DeliveryLocationDraft | undefined, preferred = false) {
    return storefrontFulfilment(features, draft, preferred) === "delivery"
        ? draft ? "/delivery/check" : "/delivery/check?location=1"
        : "/cart";
}
