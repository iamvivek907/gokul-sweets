"use client";

import Link from "next/link";
import {useSyncExternalStore} from "react";
import {setDeliveryLocationDraft} from "@/lib/deliveryLocationDraft";
import {T} from "@/lib/language";
import CustomerIcon from "@/components/customer/CustomerIcon";
import {useSelectedBranch} from "@/hooks/useSelectedBranch";
import {useCart} from "@/hooks/useCart";
import {useStorefrontFeatures} from "@/hooks/useStorefrontFeatures";
import {modernDeliveryEnabled} from "@/lib/storefrontFulfilment";
import {getPendingOrderSnapshot, getServerPendingOrderSnapshot, parsePendingOrder, subscribeToPendingOrder} from "@/lib/pendingOrderStorage";

export default function FulfillmentNavigation({mode, available}: {mode: "pickup" | "delivery"; available: boolean}) {
    const modern = modernDeliveryEnabled(useStorefrontFeatures());
    const {branch} = useSelectedBranch();
    const {branchId, isEmpty} = useCart();
    const pickupBranch = branch && (isEmpty || branchId === branch.id) ? branch : null;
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
    if (modern) return <nav aria-label="Fulfilment" className="ux-checkout-context mx-auto max-w-5xl">
        <div className="ux-checkout-context-icon"><CustomerIcon kind="pin"/></div>
        <div className="ux-checkout-context-copy">
            <small><T text={mode === "pickup" && pickupBranch ? "Collect from" : "Ordering method"}/></small>
            <strong><T text={mode === "pickup" ? "Pickup" : "Delivery"}/>{mode === "pickup" && pickupBranch ? ` · ${pickupBranch.name}` : ""}</strong>
        </div>
        {mode === "pickup" ? <Link href="/delivery/check?location=1"><T text="Switch to delivery"/></Link>
            : <Link href="/cart" onNavigate={() => setDeliveryLocationDraft(undefined)}><T text="Switch to pickup"/></Link>}
    </nav>;
    const tab = "inline-flex min-h-11 items-center justify-center rounded-lg px-4 font-semibold";
    const pickup = mode === "pickup"
        ? <span aria-current="page" className={`${tab} bg-[#7a1625] text-white`}><T text="Pickup" /></span>
        : <Link href="/cart" onNavigate={() => setDeliveryLocationDraft(undefined)} className={`${tab} border border-current`}><T text="Pickup" /></Link>;
    const delivery = mode === "delivery"
        ? <span aria-current="page" className={`${tab} bg-[#7a1625] text-white`}><T text="Delivery" /></span>
        : <Link href="/delivery/check" className={`${tab} border border-current`}><T text="Delivery" /></Link>;
    return <nav aria-label="Fulfilment" className="ux-checkout-mode mx-auto flex max-w-5xl gap-2 px-4 py-3">
        {pickup}{delivery}
    </nav>;
}
