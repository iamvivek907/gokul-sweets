"use client";
import Link from "next/link";
import {useSyncExternalStore} from "react";
import {T} from "@/lib/language";
import {getDeliveryLocationDraft, hasDeliveryModePreference, setDeliveryLocationDraft, subscribeDeliveryLocationDraft} from "@/lib/deliveryLocationDraft";
import {useCart} from "@/hooks/useCart";
import {useSelectedBranch} from "@/hooks/useSelectedBranch";
import {useStorefrontFeatures} from "@/hooks/useStorefrontFeatures";
import {createCartFingerprint} from "@/lib/cartFingerprint";
import {usePickupClock} from "@/hooks/usePickupClock";
import {arrivalPreferenceIsFuture} from "@/lib/deliveryArrival";
import {deliveryScheduleIsFuture, modernDeliveryEnabled} from "@/lib/storefrontFulfilment";
import CustomerIcon from "@/components/customer/CustomerIcon";

export default function StorefrontFulfilment({home = false}: {home?: boolean}) {
    const features = useStorefrontFeatures();
    const draft = useSyncExternalStore(subscribeDeliveryLocationDraft, getDeliveryLocationDraft, () => undefined);
    const deliveryMode = useSyncExternalStore(subscribeDeliveryLocationDraft, hasDeliveryModePreference, () => false);
    const now = usePickupClock(Boolean(draft?.schedule || draft?.arrivalPreference));
    const cart = useCart();
    const {branch} = useSelectedBranch();
    if (!modernDeliveryEnabled(features)) return null;
    const locationHref = home ? "/delivery/check?location=1&from=home" : "/delivery/check?location=1";
    const schedule = draft?.schedule;
    const preference = draft?.arrivalPreference;
    const validPreference = !!preference && preference.branchId === branch?.id && !!now
        && arrivalPreferenceIsFuture(preference, new Date(now));
    const matches = !!schedule && schedule.branchId === cart.branchId
        && (!branch || schedule.branchId === branch.id) && !cart.meals?.length
        && schedule.fingerprint === createCartFingerprint(cart.items) && deliveryScheduleIsFuture(schedule, now);
    return <section className="storefront-fulfilment" data-delivery={deliveryMode} aria-label="Ordering method">
        <div className="storefront-fulfilment-tabs" aria-label="Fulfilment">
            {deliveryMode ? <span aria-current="true"><T text="Delivery"/></span>
                : <Link href={locationHref}><T text="Delivery"/></Link>}
            {deliveryMode ? <button type="button" onClick={() => setDeliveryLocationDraft(undefined)}><T text="Pickup"/></button>
                : <span aria-current="true"><T text="Pickup"/></span>}
        </div>
        {deliveryMode && !draft ? <Link className="storefront-fulfilment-address" href={locationHref}>
            <CustomerIcon kind="pin"/><span><strong><T text="Choose delivery address"/></strong><small><T text="Select a saved address or confirm a map pin to continue."/></small></span><span aria-hidden="true">›</span>
        </Link> : draft ? <>
            <Link className="storefront-fulfilment-address" href={locationHref}>
                <CustomerIcon kind="pin"/>
                <span><small><T text="Deliver to"/></small><strong>{draft.locality}</strong><small><T text="Change delivery address"/></small></span>
                <span aria-hidden="true">›</span>
            </Link>
            {cart.meals?.length ? <div className="storefront-fulfilment-time"><p role="status"><T text="App-exclusive meals currently support pickup only."/></p><button type="button" onClick={()=>setDeliveryLocationDraft(undefined)}><T text="Switch to pickup"/></button></div>
                : <div className="storefront-fulfilment-time">
                    <span className="storefront-arrival"><span aria-hidden="true">◷</span><span>{preference ? validPreference ? `${preference.date} · ${preference.time} IST` : <T text="Choose a new delivery time"/> : matches ? `${schedule.date} · ${schedule.label}` : <T text="As soon as possible"/>}</span></span>
                    <Link href="/delivery/check?schedule=1"><T text={preference ? "Change time" : "Schedule for later"}/></Link>
                </div>}
        </> : <>
            {branch && !home && <p><T text="Collect from"/> · {branch.name}</p>}
            {home && <Link href={locationHref} className="storefront-fulfilment-address">
                <CustomerIcon kind="pin"/><span><strong><T text="Where should we deliver?"/></strong><small><T text="Use a saved address or choose on the map"/></small></span><span aria-hidden="true">›</span>
            </Link>}
        </>}
    </section>;
}
