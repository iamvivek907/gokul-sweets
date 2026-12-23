"use client";

import {useEffect, useMemo, useState, useSyncExternalStore} from "react";
import {getDeliveryLocationDraft, subscribeDeliveryLocationDraft} from "@/lib/deliveryLocationDraft";
import {arrivalPreferenceIsFuture} from "@/lib/deliveryArrival";
import {datedMenuAvailable, menuServiceDeadline} from "@/lib/datedMenuAvailability";
import {businessDateOffset} from "@/lib/businessTime";
import {apiClient} from "@/services/apiClient";
import type {MenuProduct} from "@/types/menu";

/** No location or eligible response means browsing only. Never reuse a different address's result. */
export function useDeliveryMenuPreview(enabled: boolean, branchId: number | undefined, products: MenuProduct[]) {
    const location = useSyncExternalStore(subscribeDeliveryLocationDraft, getDeliveryLocationDraft, () => undefined);
    const [revision, setRevision] = useState(0);
    const preference = location?.arrivalPreference;
    const date = preference?.date ?? businessDateOffset(0);
    const expired = !!preference && (!arrivalPreferenceIsFuture(preference) || preference.branchId !== branchId);
    const items = useMemo(() => products.filter(product => preference ? datedMenuAvailable(product) : product.available)
        .map(product => ({productId: product.id, quantity: product.saleMode === "WEIGHT" ? null : 1,
            weightGrams: product.saleMode === "WEIGHT" ? product.minimumWeightGrams : null})), [products, preference]);
    const [result, setResult] = useState<{location: typeof location; branchId: number; items: typeof items; date: string;
        revision: number; ids: Set<number> | null}>();
    useEffect(() => {
        if (!enabled) return;
        const refresh = () => setRevision(value => value + 1);
        const timer = window.setInterval(refresh, 60_000);
        window.addEventListener("focus", refresh);
        return () => {window.clearInterval(timer); window.removeEventListener("focus", refresh);};
    }, [enabled]);
    useEffect(() => {
        if (!enabled || !location || !branchId || expired) return;
        const controller = new AbortController();
        const check = async () => {
            const ids = new Set<number>();
            try {
                for (let i = 0; i < items.length; i += 50) {
                    const url = "/api/storefront/delivery/menu-preview" + (preference ? "?preferredArrival=" + encodeURIComponent(preference.time) : "");
                    const response = await apiClient<{availableProductIds: number[]}>(url, {
                        method: "POST", credentials: "omit",
                        body: JSON.stringify({branchId, locality: location.locality, postalCode: location.postalCode,
                            serviceDate: date, ...location.point, items: items.slice(i, i + 50)}),
                        signal: AbortSignal.any([controller.signal, AbortSignal.timeout(20_000)])
                    });
                    response.availableProductIds.forEach(id => ids.add(id));
                }
                if (!controller.signal.aborted) setResult({location, branchId, date, items, revision, ids});
            } catch {
                if (!controller.signal.aborted) setResult({location, branchId, date, items, revision, ids: null});
            }
        };
        void check();
        return () => controller.abort();
    }, [enabled, location, branchId, expired, items, date, preference, revision]);
    const current = enabled && !expired && result && result.location === location && result.branchId === branchId
        && result.date === date && result.items === items && result.revision === revision ? result : undefined;
    return {ids: current?.ids ?? null,
        allows: (productId: number) => {
            if (!current?.ids?.has(productId) || getDeliveryLocationDraft() !== location) return false;
            if (preference) return arrivalPreferenceIsFuture(preference);
            const product = products.find(item => item.id === productId);
            return !!product?.available && performance.now() < (menuServiceDeadline(product) ?? Infinity)
                && date === businessDateOffset(0);
        },
        pending: enabled && !!location && !expired && !current,
        error: !!current && current.ids === null, expired, hasLocation: !!location,
        retry: () => setRevision(value => value + 1)};
}
