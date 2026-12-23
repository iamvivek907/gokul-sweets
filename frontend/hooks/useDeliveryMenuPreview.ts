"use client";

import {useEffect, useMemo, useRef, useState, useSyncExternalStore} from "react";
import {getDeliveryLocationDraft, subscribeDeliveryLocationDraft} from "@/lib/deliveryLocationDraft";
import {arrivalPreferenceIsFuture, chooseDeliveryWindow, type ArrivalWindow} from "@/lib/deliveryArrival";
import {datedMenuAvailable, menuServiceDeadline} from "@/lib/datedMenuAvailability";
import {businessDateOffset} from "@/lib/businessTime";
import {apiClient, ApiError} from "@/services/apiClient";
import type {MenuProduct} from "@/types/menu";

export type DeliveryPreviewItem = {productId: number; quantity: number | null; weightGrams: number | null};

/** Advisory checks are scoped to the confirmed location; checkout still reserves authoritatively. */
export function useDeliveryMenuPreview(enabled: boolean, branchId: number | undefined, products: MenuProduct[]) {
    const location = useSyncExternalStore(subscribeDeliveryLocationDraft, getDeliveryLocationDraft, () => undefined);
    const [revision, setRevision] = useState(0);
    const [clock, setClock] = useState(0);
    const preference = location?.arrivalPreference;
    const date = preference?.date ?? businessDateOffset(0);
    const expired = !!preference && (!arrivalPreferenceIsFuture(preference) || preference.branchId !== branchId);
    const itemKey = useMemo(() => JSON.stringify(products.filter(product => preference ? datedMenuAvailable(product) : product.available)
        .map(product => ({productId: product.id, quantity: product.saleMode === "WEIGHT" ? null : 1,
            weightGrams: product.saleMode === "WEIGHT" ? product.minimumWeightGrams : null}))), [products, preference]);
    const items = useMemo(() => JSON.parse(itemKey) as DeliveryPreviewItem[], [itemKey]);
    type Scope = {location: typeof location; branchId: number; itemKey: string; date: string};
    const [result, setResult] = useState<Scope & {ids: Set<number>; checkedAt: number}>();
    const [failure, setFailure] = useState<Scope>();
    const lastRefresh = useRef(0);
    useEffect(() => {
        if (!enabled) return;
        const refresh = () => {
            if (document.visibilityState === "hidden" || Date.now() - lastRefresh.current < 30_000) return;
            lastRefresh.current = Date.now();
            setClock(lastRefresh.current);
            setRevision(value => value + 1);
        };
        const timer = window.setInterval(refresh, 60_000);
        window.addEventListener("focus", refresh);
        return () => {window.clearInterval(timer); window.removeEventListener("focus", refresh);};
    }, [enabled]);
    useEffect(() => {
        if (!enabled || !location || !branchId || expired) return;
        const controller = new AbortController();
        const scope = {location, branchId, itemKey, date};
        lastRefresh.current = Date.now();
        const check = async () => {
            const ids = new Set<number>();
            try {
                for (let i = 0; i < items.length; i += 50) {
                    const url = "/api/storefront/delivery/menu-preview" + (preference ? "?preferredArrival=" + encodeURIComponent(preference.time) : "");
                    const fetchBatch = () => apiClient<{availableProductIds: number[]}>(url, {
                        method: "POST", credentials: "omit",
                        body: JSON.stringify({branchId, locality: location.locality, postalCode: location.postalCode,
                            serviceDate: date, ...location.point, items: items.slice(i, i + 50)}),
                        signal: AbortSignal.any([controller.signal, AbortSignal.timeout(20_000)])
                    });
                    let response;
                    try {response=await fetchBatch();}
                    catch (error) {
                        if (!(error instanceof ApiError) || ![429,502,503,504].includes(error.status) || controller.signal.aborted) throw error;
                        await new Promise<void>(resolve=>window.setTimeout(resolve,Math.min(5000,Math.max(1000,error.retryAfterMs??1500))));
                        if(controller.signal.aborted)return;
                        response=await fetchBatch();
                    }
                    response.availableProductIds.forEach(id => ids.add(id));
                }
                if (!controller.signal.aborted) {
                    const checkedAt = Date.now();
                    setClock(checkedAt);setResult({...scope, ids, checkedAt});setFailure(undefined);
                }
            } catch {
                if (!controller.signal.aborted) {setClock(Date.now());setFailure(scope);}
            }
        };
        const timer=window.setTimeout(()=>void check(),150);
        return () => {window.clearTimeout(timer);controller.abort();};
    }, [enabled, location, branchId, expired, items, itemKey, date, preference, revision]);
    const matches = (value: Scope | undefined) => enabled && !expired && !!value && value.location === location
        && value.branchId === branchId && value.date === date && value.itemKey === itemKey;
    // Keep the last same-scope, short-lived result while refreshing. Never keep it across an
    // address, date, branch or product-membership change.
    const current = result && matches(result) && clock - result.checkedAt < 120_000 ? result : undefined;
    const error = matches(failure);
    return {ids: current?.ids ?? null,
        allows: (productId: number) => {
            if (!current?.ids.has(productId) || Date.now() - current.checkedAt >= 120_000 || getDeliveryLocationDraft() !== location) return false;
            if (preference) return arrivalPreferenceIsFuture(preference);
            const product = products.find(item => item.id === productId);
            return !!product?.available && performance.now() < (menuServiceDeadline(product) ?? Infinity)
                && date === businessDateOffset(0);
        },
        /** Recheck the prospective entire cart (actual weights and quantities, common arrival). */
        verifyCart: async (requested: DeliveryPreviewItem[], signal: AbortSignal) => {
            if (!enabled || !location || !branchId || expired || getDeliveryLocationDraft() !== location) return false;
            if (!requested.length || requested.length > 50) return false;
            const response = await apiClient<{provisionalWindows: ArrivalWindow[]}>("/api/storefront/delivery/quote", {
                method: "POST", credentials: "omit", body: JSON.stringify({branchId, locality: location.locality,
                    postalCode: location.postalCode, serviceDate: date, preferredArrival: preference?.time, ...location.point, items: requested}),
                signal: AbortSignal.any([signal, AbortSignal.timeout(8000)])
            });
            return !signal.aborted && getDeliveryLocationDraft() === location
                && (preference ? arrivalPreferenceIsFuture(preference) : date === businessDateOffset(0))
                && !!chooseDeliveryWindow(response.provisionalWindows, preference);
        },
        pending: enabled && !!location && !expired && !current && !error,
        error, expired, hasLocation: !!location,
        retry: () => {setFailure(undefined);setRevision(value => value + 1);}};
}
