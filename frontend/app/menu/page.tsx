"use client";

import {Suspense, useSyncExternalStore} from "react";
import Link from "next/link";
import {getDeliveryLocationDraft, hasDeliveryModePreference, subscribeDeliveryLocationDraft} from "@/lib/deliveryLocationDraft";
import {useCart} from "@/hooks/useCart";
import {useSelectedBranch} from "@/hooks/useSelectedBranch";
import {createCartFingerprint} from "@/lib/cartFingerprint";
import BrandLoading from "@/components/common/BrandLoading";
import AppShell
    from "@/components/layout/AppShell";

import MenuScreen
    from "@/components/menu/MenuScreen";
import {usePhoneViewport} from "@/hooks/usePhoneViewport";
import StorefrontFulfilment from "@/components/menu/StorefrontFulfilment";
import {deliveryScheduleIsFuture, modernDeliveryEnabled, storefrontFulfilment} from "@/lib/storefrontFulfilment";
import {usePickupClock} from "@/hooks/usePickupClock";
import {useStorefrontFeatures} from "@/hooks/useStorefrontFeatures";


export default function MenuPage() {
    const features = useStorefrontFeatures();
    const phone=usePhoneViewport();
    const cart = useCart();
    const {branch} = useSelectedBranch();
    const draft = useSyncExternalStore(subscribeDeliveryLocationDraft, getDeliveryLocationDraft, () => undefined);
    const preference = useSyncExternalStore(subscribeDeliveryLocationDraft, hasDeliveryModePreference, () => false);
    const now = usePickupClock(Boolean(draft?.schedule));
    const schedule = draft?.schedule;
    const scheduleMatchesCart = !!schedule && schedule.branchId === cart.branchId
        && (!branch || schedule.branchId === branch.id) && !cart.meals?.length
        && schedule.fingerprint === createCartFingerprint(cart.items) && deliveryScheduleIsFuture(schedule, now);
    const modern = modernDeliveryEnabled(features);
    const deliveryMode = storefrontFulfilment(features, draft, preference) === "delivery";
    const deliveryReady = features?.deliveryLocalityCheck && features?.deliveryAddressBoundaries && features.deliveryCheckout;

    return (
        <AppShell showSocialPopup={!(phone===true&&features?.simplifiedCheckout&&features.checkoutExperienceV2)} editorial={features?.contextualStorefrontV2 === true}>

            {modern && <StorefrontFulfilment/>}
            {!modern && deliveryReady && <nav aria-label="Delivery options" className="mx-auto flex max-w-6xl flex-wrap gap-x-4 px-4 text-sm font-semibold text-[#771e39]">
                <Link className="inline-flex min-h-11 items-center" href="/delivery/check?location=1">
                    {draft ? "Change delivery address" : "Set delivery address"}
                </Link>
                {draft && <Link className="inline-flex min-h-11 items-center" href="/delivery/check?schedule=1">
                    {schedule ? scheduleMatchesCart ? `${schedule.date} · ${schedule.label}` : "Recheck delivery time" : "Schedule delivery"}
                </Link>}
            </nav>}
            <Suspense fallback={<BrandLoading />}>
                <MenuScreen deliveryMode={deliveryMode} />
            </Suspense>

        </AppShell>
    );
}
