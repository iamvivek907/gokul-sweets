import type {StorefrontFeatures} from "@/hooks/useStorefrontFeatures";
import type {DeliveryLocationDraft} from "./deliveryLocationDraft";

/** The modern fulfilment selector only runs where the complete delivery checkout is enabled. */
export function modernDeliveryEnabled(features: StorefrontFeatures | null | undefined): boolean {
    return Boolean((features?.futuristicStorefrontV2 || features?.checkoutExperienceV2)
        && features?.deliveryLocalityCheck && features.deliveryAddressBoundaries && features.deliveryCheckout);
}
export function storefrontFulfilment(features: StorefrontFeatures | null | undefined, draft: DeliveryLocationDraft | undefined) {
    return modernDeliveryEnabled(features) && draft ? "delivery" : "pickup";
}

/** A saved pin is already explicitly confirmed; invalid/absent pins must be selected again. */
export function savedDeliveryPoint(address: {latitude?: number | null; longitude?: number | null}) {
    const {latitude, longitude} = address;
    return typeof latitude === "number" && typeof longitude === "number" && Number.isFinite(latitude)
        && Number.isFinite(longitude) && Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180
        ? {latitude, longitude} : null;
}
