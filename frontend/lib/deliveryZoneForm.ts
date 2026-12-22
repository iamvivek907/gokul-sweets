import type {ZoneConfiguration} from "@/services/adminDeliveryZonesApi";

/** Product selection order is not a meaningful configuration change. */
export function zoneConfigurationChanged(original: ZoneConfiguration, current: ZoneConfiguration): boolean {
    return original.locality !== current.locality || original.postalCode !== current.postalCode
        || original.opensAt !== current.opensAt || original.closesAt !== current.closesAt
        || original.active !== current.active || original.riderPaused !== current.riderPaused
        || JSON.stringify([...original.productIds].sort((a,b)=>a-b)) !== JSON.stringify([...current.productIds].sort((a,b)=>a-b));
}
