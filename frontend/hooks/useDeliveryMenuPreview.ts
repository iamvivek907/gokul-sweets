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

type Decision = {available: boolean; checkedAt: number};
const fresh = (decision: Decision | undefined, now: number) => !!decision && now - decision.checkedAt < 120_000;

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
    type Progress = Scope & {decisions: Map<number, Decision>; remaining: number[]};
    const progress = useRef<Progress | undefined>(undefined);
    const [result, setResult] = useState<Progress>();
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
        if (!enabled || !location || !branchId || expired) {progress.current = undefined; return;}
        const controller = new AbortController();
        const release = refreshGate.acquire();
        const scope = {location, branchId, itemKey, date};
        lastRefresh.current = Date.now();
        const check = async () => {
            const previous = progress.current;
            const sameScope = previous?.location === location && previous.branchId === branchId
                && previous.itemKey === itemKey && previous.date === date;
            const decisions = new Map(sameScope ? previous.decisions : undefined);
            const byId = new Map(items.map(item => [item.productId, item]));
            // Finish an interrupted sweep first; append expired decisions rather than starving
            // later products by repeatedly beginning with the first batch.
            const unfinished = sameScope ? previous.remaining : [];
            const queue = unfinished.length
                ? [...new Set([...unfinished, ...items.filter(item => !fresh(decisions.get(item.productId), Date.now())).map(item => item.productId)])]
                : items.map(item => item.productId);
            let remainingIds = queue;
            const publish = () => {
                const snapshot = {...scope, decisions: new Map(decisions), remaining: [...remainingIds]};
                progress.current = snapshot;
                setClock(Date.now()); setMonotonicClock(performance.now()); setResult(snapshot);
            };
            const deadline = AbortSignal.timeout(110_000);
            try {
                while (remainingIds.length) {
                    const remaining = remainingIds.slice(0, 50).map(id => byId.get(id)!);
                    const checkedAt = Date.now();
                    const url = "/api/storefront/delivery/menu-preview?progressive=true" + (preference ? "&preferredArrival=" + encodeURIComponent(preference.time) : "");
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
                    if (controller.signal.aborted) return;
                    if (deadline.aborted) throw new Error("Delivery availability check timed out.");
                    const available = new Set(response.availableProductIds);
                    const unchecked = new Set(response.uncheckedProductIds ?? []);
                    const decided = remaining.filter(item => !unchecked.has(item.productId));
                    if (!decided.length) throw new Error("Delivery preview did not advance.");
                    for (const item of decided) decisions.set(item.productId, {available: available.has(item.productId), checkedAt});
                    const resolved = new Set(decided.map(item => item.productId));
                    remainingIds = remainingIds.filter(id => !resolved.has(id));
                    publish();
                    setFailure(undefined);
                }
                if (!controller.signal.aborted) {publish(); setFailure(undefined);}
            } catch {
                if (!controller.signal.aborted) {publish(); setFailure(scope);}
            } finally {release(!controller.signal.aborted);}
        };
        const timer=window.setTimeout(()=>void check(),150);
        return () => {window.clearTimeout(timer);controller.abort();release(false);};
    }, [enabled, location, branchId, expired, items, itemKey, date, preference, revision, refreshGate]);
    const matches = (value: Scope | undefined) => enabled && !expired && !!value && value.location === location
        && value.branchId === branchId && value.date === date && value.itemKey === itemKey;
    // Keep the last same-scope, short-lived result while refreshing. Never keep it across an
    // address, date, branch or product-membership change.
    const current = result && matches(result) ? result : undefined;
    const freshDecisions = useMemo(() => new Map([...current?.decisions ?? []].filter(([, decision]) => fresh(decision, clock))), [current, clock]);
    const allFresh = !!current && items.every(item => freshDecisions.has(item.productId));
    const freshIds = useMemo(() => new Set([...freshDecisions].filter(([, decision]) => decision.available).map(([id]) => id)), [freshDecisions]);
    const visibleIds = useMemo(() => {
        if (!current || (!allFresh && !freshIds.size)) return null;
        return deliveryVisibleProductIds(freshIds, products, !!preference, monotonicClock);
    }, [current, allFresh, freshIds, preference, products, monotonicClock]);
    const waitingForServiceRefresh = !!freshIds.size && !visibleIds?.size && !preference;
    useEffect(() => {
        if (!current) return;
        const now = Date.now();
        const expires = Math.min(...[...current.decisions.values()].filter(decision => fresh(decision, clock))
            .map(decision => decision.checkedAt + 120_000 - now));
        const cutoff = preference
            ? Date.parse(preference.date + "T" + preference.time + ":00+05:30") - now
            : Math.min(...products.filter(product => visibleIds?.has(product.id))
                .map(product => (menuServiceDeadline(product) ?? Infinity) - performance.now()));
        const next = Math.min(expires, cutoff);
        if (!Number.isFinite(next)) return;
        const timer = window.setTimeout(() => {
            setClock(Date.now());
            setMonotonicClock(performance.now());
            if (!preference && cutoff <= expires) refreshGate.request();
        }, Math.max(0, next) + 1);
        return () => window.clearTimeout(timer);
    }, [current, clock, products, preference, visibleIds, refreshGate]);
    const error = matches(failure) && (!allFresh || waitingForServiceRefresh);
    return {ids: waitingForServiceRefresh ? null : visibleIds,
        allows: (productId: number) => {
            // Re-read progress after an asynchronous cart quote, not the render's old decision.
            const latest = progress.current;
            const decision = latest?.decisions.get(productId);
            if (!matches(latest) || !decision?.available || !fresh(decision, Date.now()) || getDeliveryLocationDraft() !== location) return false;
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
        pending: enabled && !!location && !expired && (!allFresh || waitingForServiceRefresh) && !error,
        error, complete: allFresh && !waitingForServiceRefresh && !error, expired, hasLocation: !!location,
        retry: () => {setFailure(undefined);refreshGate.request();}};
}
