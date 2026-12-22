"use client";

import Link from "next/link";
import {useSyncExternalStore} from "react";
import {setDeliveryLocationDraft} from "@/lib/deliveryLocationDraft";
import {T} from "@/lib/language";
import {getPendingOrderSnapshot, getServerPendingOrderSnapshot, parsePendingOrder, subscribeToPendingOrder} from "@/lib/pendingOrderStorage";

export default function FulfillmentNavigation({mode, available}: {mode: "pickup" | "delivery"; available: boolean}) {
    const pending = parsePendingOrder(useSyncExternalStore(
        subscribeToPendingOrder, getPendingOrderSnapshot, getServerPendingOrderSnapshot
    ));

    if (pending) {
        return <nav aria-label="Checkout" className="mx-auto max-w-5xl px-4 py-3">
            <Link className="inline-flex min-h-11 items-center rounded-xl border px-4 font-semibold"
                href={`/checkout/payment/${encodeURIComponent(pending.orderNumber)}`}>
                <T text="Resume payment" />
            </Link>
        </nav>;
    }

    if (!available && mode === "pickup") return null;
    const tab = "inline-flex min-h-11 items-center justify-center rounded-lg px-4 font-semibold";
    return <nav aria-label="Fulfilment" className="ux-checkout-mode mx-auto flex max-w-5xl gap-2 px-4 py-3">
        {mode === "pickup"
            ? <span aria-current="page" className={`${tab} bg-[#7a1625] text-white`}><T text="Pickup" /></span>
            : <Link href="/cart" onNavigate={() => setDeliveryLocationDraft(undefined)} className={`${tab} border border-current`}><T text="Pickup" /></Link>}
        {mode === "delivery"
            ? <span aria-current="page" className={`${tab} bg-[#7a1625] text-white`}><T text="Delivery" /></span>
            : <Link href="/delivery/check" className={`${tab} border border-current`}><T text="Delivery" /></Link>}
    </nav>;
}
