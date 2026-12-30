"use client";
import {getCartSnapshot} from "@/lib/cartStorage";
import {cartDisplayCount} from "@/lib/cartMeals";
import MenuDiscoverySheet from "./MenuDiscoverySheet";
import {T} from "@/lib/language";
import LinkFeedback from "@/components/common/LinkFeedback";


import Link from "next/link";
import {useStorefrontFeatures} from "@/hooks/useStorefrontFeatures";
import {useState, useEffect, useSyncExternalStore} from "react";
import {startOfferArrival} from "@/lib/offerArrival";
import Image from "next/image";
import {hasDeliveryLocationDraft, hasDeliveryModePreference, subscribeDeliveryLocationDraft} from "@/lib/deliveryLocationDraft";
import {modernDeliveryEnabled} from "@/lib/storefrontFulfilment";
import {useCart} from "@/hooks/useCart";


function formatCurrency(
    amount: number
): string {

    return new Intl.NumberFormat(
        "en-IN",
        {
            style:
                "currency",
            currency:
                "INR",
            maximumFractionDigits:
                2, minimumFractionDigits: 0
        }
    ).format(
        amount
    );
}


export default function FloatingCartButton() {

    const features = useStorefrontFeatures();
    const cart = useCart();
    const {itemCount, subtotal:total} = cart;
    const [mobile, setMobile] = useState(false);
    useEffect(() => {
        const media = window.matchMedia("(max-width: 640px)");
        const update = () => setMobile(media.matches);
        update(); media.addEventListener("change", update);
        return () => media.removeEventListener("change", update);
    }, []);
    const locationSet = useSyncExternalStore(subscribeDeliveryLocationDraft, hasDeliveryLocationDraft, () => false);
    const preferred = useSyncExternalStore(subscribeDeliveryLocationDraft, hasDeliveryModePreference, () => false);
    const restoreDelivery = modernDeliveryEnabled(features) && preferred && !locationSet;
    const delivery = features?.deliveryLocalityCheck && features.deliveryAddressBoundaries && features.deliveryCheckout && locationSet && (modernDeliveryEnabled(features) || !cart.meals?.length);
    const quick = mobile && features?.simplifiedCheckout;
    const consolidated=quick&&features?.checkoutExperienceV2&&features.acceptedCheckoutQuote;
    const premium=mobile&&(features?.futuristicStorefrontV2===true||features?.checkoutExperienceV2===true)&&features?.contextualStorefrontV2===true;
    if (
        itemCount <= 0
    ) {

        return null;
    }


    return (
        <div
            data-delivery={delivery || restoreDelivery || undefined}
            className="
                gokul-floating-cart fixed
                bottom-[calc(5.5rem+env(safe-area-inset-bottom))]
                left-1/2
                z-60
                w-[calc(100vw-2rem)]
                max-w-lg
                -translate-x-1/2
            "
        >

            <Link
                data-ordering-target="cart"
                onNavigate={()=>{if(consolidated && !delivery && !restoreDelivery)startOfferArrival();}}
                href={restoreDelivery ? "/delivery/check?location=1" : delivery ? "/delivery/check" : consolidated ? "/checkout/mobile" : quick ? "/checkout/pickup" : "/cart"}
                className="
                    flex
                    min-h-16
                    w-full
                    items-center
                    justify-between
                    gap-3
                    rounded-2xl
                    bg-[#7a1625]
                    px-4
                    py-3
                    text-white!
                    shadow-[0_10px_30px_rgba(70,15,30,0.30)]
                    transition

                    hover:bg-[#5d0f1b]
                    active:scale-[0.98]

                    sm:px-5
                "
            >
                {premium ? <>
                    <span className="reference-cart-summary">
                        <span className="reference-cart-photos flex shrink-0 gap-1" aria-hidden="true">{cart.items.slice(0,2).map(item=><span className="relative grid size-8 place-items-center overflow-hidden rounded-lg" key={item.product.id}>{item.product.imageUrl?<Image src={item.product.imageUrl} alt="" width={32} height={32} className="size-full object-cover"/>:<span>G</span>}</span>)}</span>
                        <strong><span className="reference-cart-count">{cartDisplayCount(cart).meals>0?<>{cartDisplayCount(cart).meals} <T text={cartDisplayCount(cart).meals===1?"meal":"meals"}/>{cartDisplayCount(cart).items>0&&<> + {cartDisplayCount(cart).items} <T text="items"/></>}</>:<>{itemCount} <T text={itemCount===1?"item":"items"}/></>}</span><span className="reference-cart-total">{formatCurrency(total)}</span></strong>
                    </span>
                    <span className="reference-cart-action"><T text={restoreDelivery ? "Choose address" : "View cart"}/> <span aria-hidden="true">→</span></span>
                </> : <>
                <div
                    className="
                        flex
                        min-w-0
                        items-center
                        gap-3
                    "
                >

                    <div
                        className="
                            flex
                            h-10
                            w-10
                            shrink-0
                            items-center
                            justify-center
                            rounded-full
                            bg-white
                            text-sm
                            font-bold
                            text-[#7a1625]
                        "
                    >
                        <span key={itemCount} className="mobile-cart-count">{itemCount}</span>
                    </div>


                    <div
                        className="
                            min-w-0
                        "
                    >

                        <p
                            className="
                                text-xs
                                text-white/75!
                            "
                        >
                            {
                                itemCount === 1
                                    ? "1 item"
                                    : `${itemCount} items`
                            }
                        </p>


                        <p
                            className="
                                truncate
                                font-bold
                                text-white!
                            "
                        >
                            <T text={restoreDelivery ? "Choose delivery address" : delivery ? "View cart" : consolidated ? premium ? "View cart" : "Continue" : quick ? "Choose pickup" : "View Cart"} /></p>

                    </div>

                </div>


                <div
                    className="
                        shrink-0
                        text-right
                    "
                >

                    <p
                        className="
                            font-bold
                            text-white!
                        "
                    >
                        {
                            formatCurrency(
                                total
                            )
                        }
                    </p>


                    <p
                        className="
                            text-xs
                            text-white/75!
                        "
                    >
                        →
                    </p>

                </div>
                </>}
            <LinkFeedback /></Link>
            <ClearCartControl snapshot={cart.snapshot} clearCart={cart.clearCart}/>

        </div>
    );
}

/** The confirmation belongs to the cart that was visible when it was opened. */
function ClearCartControl({snapshot,clearCart}:{snapshot:string;clearCart:(expectedSnapshot:string)=>boolean}) {
    const [confirmation,setConfirmation]=useState<{snapshot:string;notice?:string}|null>(null);
    const close=()=>setConfirmation(null);
    const notice=confirmation?.notice;
    function confirm() {
        if(!confirmation||notice)return;
        try {
            if(clearCart(confirmation.snapshot)){close();return;}
            setConfirmation({...confirmation,notice:"Your cart changed. Close this dialog and review it before clearing."});
        } catch {
            setConfirmation({...confirmation,notice:"Couldn’t update your cart. Try again."});
        }
    }

    return <>
        <button type="button" className="floating-cart-delete" aria-label="Clear cart" onClick={()=>setConfirmation({snapshot,notice:getCartSnapshot()!==snapshot?"Your cart changed. Close this dialog and review it before clearing.":undefined})}>
            <svg aria-hidden="true" width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round"><path d="M3 6h18M9 6V4h6v2M5 6l1 14h12l1-14M10 10v6M14 10v6"/></svg>
        </button>
        {confirmation&&<MenuDiscoverySheet title="Clear cart?" className="floating-cart-clear-dialog" returnFocusId="gokul-menu-search" onClose={close}>
            {notice?<p role="alert"><T text={notice}/></p>:<p><T text="Are you sure you want to clear your cart?"/></p>}
            <div className="floating-cart-clear-actions">
                <button type="button" onClick={close}><T text="No, keep cart"/></button>
                <button type="button" disabled={!!notice} onClick={confirm}><T text="Yes, clear cart"/></button>
            </div>
        </MenuDiscoverySheet>}
    </>;
}
