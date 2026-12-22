"use client";
import Link from "next/link";
import {useSyncExternalStore} from "react";
import {T} from "@/lib/language";
import {getDeliveryLocationDraft, setDeliveryLocationDraft, subscribeDeliveryLocationDraft} from "@/lib/deliveryLocationDraft";
import {useCart} from "@/hooks/useCart";
import {useSelectedBranch} from "@/hooks/useSelectedBranch";
import {useStorefrontFeatures} from "@/hooks/useStorefrontFeatures";
import {createCartFingerprint} from "@/lib/cartFingerprint";
import {modernDeliveryEnabled} from "@/lib/storefrontFulfilment";
import CustomerIcon from "@/components/customer/CustomerIcon";

export default function StorefrontFulfilment({home = false}: {home?: boolean}) {
    const features = useStorefrontFeatures();
    const draft = useSyncExternalStore(subscribeDeliveryLocationDraft, getDeliveryLocationDraft, () => undefined);
    const cart = useCart();
    const {branch} = useSelectedBranch();
    if (!modernDeliveryEnabled(features)) return null;
    const locationHref = home ? "/delivery/check?location=1&from=home" : "/delivery/check?location=1";
    const schedule = draft?.schedule;
    const matches = !!schedule && schedule.branchId === cart.branchId
        && (!branch || schedule.branchId === branch.id) && !cart.meals?.length
        && schedule.fingerprint === createCartFingerprint(cart.items) && schedule.date >= (features?.today ?? "");
    return <section className="storefront-fulfilment" aria-label="Ordering method">
        <div className="storefront-fulfilment-tabs" aria-label="Fulfilment">
            {draft ? <button type="button" onClick={() => setDeliveryLocationDraft(undefined)}><T text="Pickup"/></button>
                : <span aria-current="true"><T text="Pickup"/></span>}
            {draft ? <span aria-current="true"><T text="Delivery"/></span>
                : <Link href={locationHref}><T text="Delivery"/></Link>}
        </div>
        {draft ? <>
            <Link className="storefront-fulfilment-address" href={locationHref}>
                <CustomerIcon kind="pin"/>
                <span><small><T text="Deliver to"/></small><strong>{draft.locality}</strong><small><T text="Change delivery address"/></small></span>
                <span aria-hidden="true">›</span>
            </Link>
            {cart.meals?.length ? <p role="status"><T text="App-exclusive meals currently support pickup only. Keep your meal and choose pickup from the menu."/></p>
                : <div className="storefront-fulfilment-time">
                    <span>{matches ? `${schedule.date} · ${schedule.label}` : <T text="Delivery time confirmed at checkout"/>}</span>
                    {cart.items.length > 0 && <Link href="/delivery/check?schedule=1"><T text={schedule && !matches ? "Recheck delivery time" : "Schedule delivery"}/></Link>}
                </div>}
        </> : <>
            {branch && !home && <p><T text="Collect from"/> · {branch.name}</p>}
            {home && <Link href={locationHref} className="storefront-fulfilment-address">
                <CustomerIcon kind="pin"/><span><strong><T text="Where should we deliver?"/></strong><small><T text="Use a saved address or choose on the map"/></small></span><span aria-hidden="true">›</span>
            </Link>}
        </>}
    </section>;
}
