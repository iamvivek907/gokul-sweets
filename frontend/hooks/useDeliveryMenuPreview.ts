"use client";

import {useEffect, useMemo, useRef, useState, useSyncExternalStore} from "react";
import {getDeliveryLocationDraft, subscribeDeliveryLocationDraft} from "@/lib/deliveryLocationDraft";
import {arrivalPreferenceIsFuture, chooseLiveDeliveryWindow, type ArrivalWindow} from "@/lib/deliveryArrival";
import {datedMenuAvailable, menuServiceDeadline, deliveryVisibleProductIds} from "@/lib/datedMenuAvailability";
import {createMenuPreviewRefresh} from "@/lib/menuPreviewRefresh";
import {businessDateOffset} from "@/lib/businessTime";
import {apiClient, ApiError} from "@/services/apiClient";
import type {MenuProduct} from "@/types/menu";

export type DeliveryPreviewItem = {productId: number; quantity: number | null; weightGrams: number | null};

/** Advisory checks are scoped to the confirmed location; checkout still reserves authoritatively. */
export function useDeliveryMenuPreview(enabled: boolean, branchId: number | undefined, products: MenuProduct[], plannedDeliveryProduction?: boolean) {
    const location = useSyncExternalStore(subscribeDeliveryLocationDraft, getDeliveryLocationDraft, () => undefined);
    const [revision, setRevision] = useState(0);
    const [clock, setClock] = useState(0);
    const [monotonicClock, setMonotonicClock] = useState(0);
    const preference = location?.arrivalPreference;
    const date = preference?.date ?? businessDateOffset(0);
    const expired = !!preference && (!arrivalPreferenceIsFuture(preference) || preference.branchId !== branchId
        || (plannedDeliveryProduction === false && preference.date > businessDateOffset(0)));
    const itemKey = useMemo(() => JSON.stringify(products.filter(product => preference ? datedMenuAvailable(product) : product.available)
        .map(product => ({productId: product.id, quantity: product.saleMode === "WEIGHT" ? null : 1,
            weightGrams: product.saleMode === "WEIGHT" ? product.minimumWeightGrams : null}))), [products, preference]);
    const items = useMemo(() => JSON.parse(itemKey) as DeliveryPreviewItem[], [itemKey]);
    type Scope = {location: typeof location; branchId: number; itemKey: string; date: string};
    const [result, setResult] = useState<Scope & {ids: Set<number>; checkedAt: number; complete: boolean}>();
    const [failure, setFailure] = useState<Scope>();
    const lastRefresh = useRef(0);
    const refreshGate = useMemo(() => createMenuPreviewRefresh(() => setRevision(value => value + 1)), []);
    useEffect(() => {
        if (!enabled) return;
        const refresh = () => {
            if (document.visibilityState === "hidden" || Date.now() - lastRefresh.current < 30_000) return;
            lastRefresh.current = Date.now();
            setClock(lastRefresh.current);
            setMonotonicClock(performance.now());
            refreshGate.request();
        };
        const timer = window.setInterval(refresh, 60_000);
        window.addEventListener("focus", refresh);
        return () => {window.clearInterval(timer); window.removeEventListener("focus", refresh);};
    }, [enabled, refreshGate]);
    useEffect(() => {
        if (!enabled || !location || !branchId || expired) return;
        const controller = new AbortController();
        const release = refreshGate.acquire();
        const scope = {location, branchId, itemKey, date};
        lastRefresh.current = Date.now();
        const check = async () => {
            const ids = new Set<number>();
            const checkedAt = Date.now();
            // Bound the complete catalogue read, not just individual batches.
            const deadline = AbortSignal.timeout(110_000);
            try {
                for (let i = 0; i < items.length; i += 50) {
                    let remaining = items.slice(i, i + 50);
                    const url = "/api/storefront/delivery/menu-preview?progressive=true" + (preference ? "&preferredArrival=" + encodeURIComponent(preference.time) : "");
                    while (remaining.length) {
                        const fetchBatch = () => apiClient<{availableProductIds: number[]; uncheckedProductIds?: number[]}>(url, {
                            method: "POST", credentials: "omit",
                            body: JSON.stringify({branchId, locality: location.locality, postalCode: location.postalCode,
                                serviceDate: date, ...location.point, items: remaining}),
                            signal: AbortSignal.any([controller.signal, deadline, AbortSignal.timeout(20_000)])
                        });
                        let response;
                        try {response=await fetchBatch();}
                        catch (error) {
                            if (!(error instanceof ApiError) || ![429,502,503,504].includes(error.status) || controller.signal.aborted || deadline.aborted) throw error;
                            await new Promise<void>(resolve=>window.setTimeout(resolve,Math.min(5000,Math.max(1000,error.retryAfterMs??1500))));
                            if(controller.signal.aborted)return;
                            if(deadline.aborted)throw new Error("Delivery availability check timed out.");
                            response=await fetchBatch();
                        }
                        response.availableProductIds.forEach(id => ids.add(id));
                        const unchecked = new Set(response.uncheckedProductIds ?? []);
                        const next = remaining.filter(item => unchecked.has(item.productId));
                        if (next.length >= remaining.length) throw new Error("Delivery preview did not advance.");
                        remaining = next;
                        if (controller.signal.aborted) return;
                        setClock(Date.now());setMonotonicClock(performance.now());
                        setResult({...scope, ids: new Set(ids), checkedAt, complete: false});
                        setFailure(undefined);
                    }
                }
                if (!controller.signal.aborted) {
                    setClock(Date.now());setMonotonicClock(performance.now());setResult({...scope, ids, checkedAt, complete: true});setFailure(undefined);
                }
            } catch {
                if (!controller.signal.aborted) {setClock(Date.now());setMonotonicClock(performance.now());setFailure(scope);}
            } finally {release(!controller.signal.aborted);}
        };
        const timer=window.setTimeout(()=>void check(),150);
        return () => {window.clearTimeout(timer);controller.abort();release(false);};
    }, [enabled, location, branchId, expired, items, itemKey, date, preference, revision, refreshGate]);
    const matches = (value: Scope | undefined) => enabled && !expired && !!value && value.location === location
        && value.branchId === branchId && value.date === date && value.itemKey === itemKey;
    // Keep the last same-scope, short-lived result while refreshing. Never keep it across an
    // address, date, branch or product-membership change.
    const current = result && matches(result) && clock - result.checkedAt < 120_000 ? result : undefined;
    // Invalidate visible products at the same deadline as the cart guard.
    const visibleIds = useMemo(() => {
        if (!current || (!current.complete && !current.ids.size)) return null;
        return deliveryVisibleProductIds(current.ids, products, !!preference, monotonicClock);
    }, [current, preference, products, monotonicClock]);
    const waitingForServiceRefresh = !!current?.ids.size && !visibleIds?.size && !preference;
    useEffect(() => {
        if (!current) return;
        const expires = current.checkedAt + 120_000 - Date.now();
        const cutoff = preference
            ? Date.parse(preference.date + "T" + preference.time + ":00+05:30") - Date.now()
            : Math.min(...products.filter(product => visibleIds?.has(product.id))
                .map(product => (menuServiceDeadline(product) ?? Infinity) - performance.now()));
        const timer = window.setTimeout(() => {
            setClock(Date.now());
            setMonotonicClock(performance.now());
        }, Math.max(0, Math.min(expires, cutoff)) + 1);
        return () => window.clearTimeout(timer);
    }, [current, products, preference, visibleIds]);
    const error = matches(failure);
    return {ids: waitingForServiceRefresh ? null : visibleIds,
        allows: (productId: number) => {
            if (!current || !visibleIds?.has(productId) || Date.now() - current.checkedAt >= 120_000 || getDeliveryLocationDraft() !== location) return false;
            if (preference) return arrivalPreferenceIsFuture(preference);
            const product = products.find(item => item.id === productId);
            return !!product?.available && performance.now() < (menuServiceDeadline(product) ?? Infinity)
                && date === businessDateOffset(0);
        },
        /** Recheck the prospective entire cart (actual weights and quantities, common arrival). */
        verifyCart: async (requested: DeliveryPreviewItem[], signal: AbortSignal) => {
            if (!enabled || !location || !branchId || expired || getDeliveryLocationDraft() !== location) return false;
            if (!requested.length || requested.length > 50) return false;
            const response = await apiClient<{provisionalWindows: ArrivalWindow[]; paymentDeadlines?: Record<string,string>}>("/api/storefront/delivery/quote", {
                method: "POST", credentials: "omit", body: JSON.stringify({branchId, locality: location.locality,
                    postalCode: location.postalCode, serviceDate: date, preferredArrival: preference?.time, ...location.point, items: requested}),
                signal: AbortSignal.any([signal, AbortSignal.timeout(8000)])
            });
            return !signal.aborted && getDeliveryLocationDraft() === location
                && (preference ? arrivalPreferenceIsFuture(preference) : date === businessDateOffset(0))
                && !!chooseLiveDeliveryWindow(response, preference);
        },
        pending: enabled && !!location && !expired && (!current || !current.complete || waitingForServiceRefresh) && !error,
        error, complete: !!current?.complete && !waitingForServiceRefresh && !error, expired, hasLocation: !!location,
        retry: () => {setFailure(undefined);refreshGate.request();}};
}
