"use client";

import {Suspense, useSyncExternalStore} from "react";
import Link from "next/link";
import {getDeliveryLocationDraft, subscribeDeliveryLocationDraft} from "@/lib/deliveryLocationDraft";
import BrandLoading from "@/components/common/BrandLoading";
import AppShell
    from "@/components/layout/AppShell";

import MenuScreen
    from "@/components/menu/MenuScreen";
import {usePhoneViewport} from "@/hooks/usePhoneViewport";
import {useStorefrontFeatures} from "@/hooks/useStorefrontFeatures";


export default function MenuPage() {
    const features = useStorefrontFeatures();
    const phone=usePhoneViewport();
    const draft = useSyncExternalStore(subscribeDeliveryLocationDraft, getDeliveryLocationDraft, () => undefined);
    const deliveryReady = features?.deliveryLocalityCheck && features?.deliveryAddressBoundaries && features.deliveryCheckout;

    return (
        <AppShell showSocialPopup={!(phone===true&&features?.simplifiedCheckout&&features.checkoutExperienceV2)} editorial={features?.contextualStorefrontV2 === true}>

            {deliveryReady && <nav aria-label="Delivery options" className="mx-auto flex max-w-6xl flex-wrap gap-x-4 px-4 text-sm font-semibold text-[#771e39]">
                <Link className="inline-flex min-h-11 items-center" href="/delivery/check?location=1">
                    {draft ? "Change delivery address" : "Set delivery address"}
                </Link>
                {draft && <Link className="inline-flex min-h-11 items-center" href="/delivery/check?schedule=1">
                    {draft.schedule ? `${draft.schedule.date} · ${draft.schedule.label}` : "Schedule delivery"}
                </Link>}
            </nav>}
            <Suspense fallback={<BrandLoading />}>
                <MenuScreen />
            </Suspense>

        </AppShell>
    );
}
