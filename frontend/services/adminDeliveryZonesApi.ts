import {adminFetch} from "@/services/adminApi";

export interface DeliveryZone {
    id: number;
    branchId: number;
    locality: string;
    postalCode: string;
    opensAt: string;
    closesAt: string;
    active: boolean;
    riderPaused: boolean;
    productIds: number[];
    revision: number;
}

export type ZoneConfiguration = Omit<DeliveryZone, "id" | "branchId" | "revision"> & {expectedRevision?: number};

async function checked(response: Response) {
    if (response.status === 404) throw new Error("Delivery zone configuration is disabled.");
    if (response.status === 401 || response.status === 403) throw new Error("You cannot manage delivery zones.");
    if (response.status === 409) {
        const details = await response.json().catch(() => null);
        throw new Error(typeof details?.message === "string" ? details.message : "Delivery zone changed. Refresh and try again.");
    }
    if (!response.ok) throw new Error("Unable to save or load delivery zones. Check the zone and product settings.");
    return response;
}

export async function listDeliveryZones(branchId: number, auth: string, signal?: AbortSignal) {
    const response = await checked(await adminFetch(`/api/admin/branches/${branchId}/delivery-zones`, auth, {signal}));
    return response.json() as Promise<DeliveryZone[]>;
}

export async function saveDeliveryZone(branchId: number, auth: string, zone: ZoneConfiguration, zoneId?: number) {
    const path = `/api/admin/branches/${branchId}/delivery-zones` + (zoneId === undefined ? "" : `/${zoneId}`);
    const response = await checked(await adminFetch(path, auth,
        {method: zoneId === undefined ? "POST" : "PUT", headers: {"Content-Type": "application/json"}, body: JSON.stringify(zone)}));
    return response.json() as Promise<DeliveryZone>;
}


export type EligibleDeliveryProduct = {productId: number; productName: string};

export async function listEligibleDeliveryProducts(branchId: number, auth: string, signal?: AbortSignal) {
    const response = await checked(await adminFetch(`/api/admin/branches/${branchId}/delivery-zones/products`, auth, {signal}));
    return response.json() as Promise<EligibleDeliveryProduct[]>;
}


export async function removeDeliveryZone(branchId: number, auth: string, zoneId: number, expectedRevision: number) {
    const response = await adminFetch(`/api/admin/branches/${branchId}/delivery-zones/${zoneId}?expectedRevision=${expectedRevision}`, auth, {method: "DELETE"});
    // A stale zone may have been archived by another administrator. The caller
    // confirms this against the current list rather than treating every 404 as success.
    if (response.status === 404) return false;
    if (response.status === 409) {
        const details = await response.json().catch(() => null);
        throw new Error(typeof details?.message === "string" ? details.message : "This zone is in use. Choose another operating zone or complete its reservations first.");
    }
    await checked(response);
    return true;
}
