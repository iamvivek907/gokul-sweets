"use client";

import FulfillmentNavigation from "@/components/checkout/FulfillmentNavigation";
import {standaloneCartItems} from "@/lib/cartMeals";
import MealCartSummary from "@/components/meal/MealCartSummary";
import BrandLoading from "@/components/common/BrandLoading";
import {T,useTranslation} from "@/lib/language";
import LinkFeedback from "@/components/common/LinkFeedback";

import PickupContext, {useDateAvailability} from "@/components/menu/PickupContext";

import {
    useEffect,
    useState, useSyncExternalStore
} from "react";

import {
    useRouter
} from "next/navigation";

import Link
    from "next/link";

import AppShell
    from "@/components/layout/AppShell";

import CartItem
    from "@/components/cart/CartItem";
import BranchConflictReview from "@/components/cart/BranchConflictReview";

import CartSummary
    from "@/components/cart/CartSummary";

import EmptyCart
    from "@/components/cart/EmptyCart";

import WeightSelectorSheet
    from "@/components/menu/WeightSelectorSheet";

import {
    useCart
} from "@/hooks/useCart";

import {
    useSelectedBranch
} from "@/hooks/useSelectedBranch";
import {useStorefrontFeatures,useStorefrontConfiguration} from "@/hooks/useStorefrontFeatures";
import {getDeliveryLocationDraft,hasDeliveryModePreference,subscribeDeliveryLocationDraft} from "@/lib/deliveryLocationDraft";
import {storefrontCartHref} from "@/lib/storefrontFulfilment";
import {usePhoneViewport} from "@/hooks/usePhoneViewport";
import {useOnlineStatus} from "@/hooks/useOnlineStatus";

import type {
    CartItem as CartItemType
} from "@/types/cart";


export default function CartPage() {
    const phone=usePhoneViewport(),online=useOnlineStatus(),{features,error,retry}=useStorefrontConfiguration(),router=useRouter();
    const compact=phone===true&&features?.simplifiedCheckout===true&&features.checkoutExperienceV2&&features.acceptedCheckoutQuote;
    const draft=useSyncExternalStore(subscribeDeliveryLocationDraft,getDeliveryLocationDraft,()=>undefined);
    const preferred=useSyncExternalStore(subscribeDeliveryLocationDraft,hasDeliveryModePreference,()=>false);
    const cartHref=storefrontCartHref(features,draft,preferred);
    const redirect=cartHref!=="/cart"?cartHref:compact?"/checkout/mobile":null;
    useEffect(()=>{if(redirect)router.replace(redirect);},[redirect,router]);
    if(phone===true&&!features&&(error||!online))return <AppShell showSocialPopup={false}><section className="mx-auto max-w-lg p-6"><h1><T text="Online ordering is taking longer to connect" /></h1><p role="alert" className="my-4">{online?error:<T text="You’re offline. Your cart is saved. Reconnect to continue." />}</p><button type="button" disabled={!online} className="min-h-11 rounded-xl border px-4 disabled:opacity-50" onClick={retry}><T text="Try again" /></button><Link href="/menu" className="ml-4 inline-flex min-h-11 items-center"><T text="Back to menu" /></Link></section></AppShell>;
    if(phone===null||(!features&&!error&&online)||phone===true&&!features||redirect)return <AppShell showSocialPopup={false}><BrandLoading label="Loading checkout…" /></AppShell>;
    return <CartContent/>;
}

function CartContent() {
    const translate = useTranslation();
    const pickupCheck = useDateAvailability();
    const features = useStorefrontFeatures();
    const online = useOnlineStatus();
    const inPlaceBranchSwitch = features?.inPlaceBranchSwitch === true;

    const router =
        useRouter();


    const {
        branch
    } =
        useSelectedBranch();


    const {
        items,
        snapshot,
        meals,
        branchId,
        itemCount,
        subtotal,
        isEmpty,
        increaseQuantity,
        decreaseQuantity,
        setItemWeight,
        removeItem,
        clearCart
    } =
        useCart();


    const [
        weightItem,
        setWeightItem
    ] =
        useState<(CartItemType & {snapshot:string}) | null>(
            null
        );


    const cartMatchesSelectedBranch =
        branch !== null
        &&
        branchId !== null
        &&
        branch.id === branchId;


    const [cartNotice, setCartNotice] = useState<string | null>(null);

    function handleClearCart() {
        if (!window.confirm(translate("Remove all items from your cart?"))) return;
        if (!clearCart(snapshot)) {
            setCartNotice("Your cart changed. Review it and try again.");
            return;
        }
        setCartNotice(null);
        setWeightItem(null);
    }

    function handleRemoveItem(productId: number, expectedSnapshot = snapshot): boolean {
        if (!removeItem(productId, expectedSnapshot)) {
            setCartNotice("Your cart changed. Review it and try again.");
            return false;
        }
        setCartNotice(null);
        if (weightItem?.product.id === productId) setWeightItem(null);
        return true;
    }

    function handleContinue() {

        if (features?.accessibleOrderingV2 && !online) return;

        if (
            !cartMatchesSelectedBranch
        ) {

            window.alert(
                "Please select the pickup branch associated with this cart before continuing."
            );

            return;
        }


        router.push(
            "/checkout/pickup"
        );
    }


    return (
        <AppShell>
            <FulfillmentNavigation mode="pickup" available={features?.deliveryLocalityCheck === true} />
            <section
                className="
                    mx-auto
                    w-full
                    min-w-0
                    max-w-[1180px]
                    px-4
                    pb-28
                    pt-5
                    sm:px-6
                    sm:pt-7
                "
            >

                <div
                    className="
                        flex
                        items-end
                        justify-between
                        gap-4
                    "
                >

                    <div
                        className="
                            min-w-0
                        "
                    >

                        <p
                            className="
                                text-xs
                                font-semibold
                                uppercase
                                tracking-[0.16em]
                                text-[#c88a20]
                            "
                        >
                            <T text="Your pickup order" /></p>


                        <h1
                            className="
                                mt-2
                                text-3xl
                                font-bold
                                tracking-tight
                                text-[#241715]
                                sm:text-4xl
                            "
                        >
                            <T text="Cart" /></h1>


                        {!isEmpty
                            && (
                                <p
                                    className="
                                        mt-2
                                        text-sm
                                        text-[#756763]
                                    "
                                >
                                    {itemCount} {itemCount === 1 ? translate("item") : translate("items")} <T text="ready for review" /></p>
                            )}

                    </div>


                    {!isEmpty
                        && (
                            <button
                                type="button"
                                onClick={
                                    handleClearCart
                                }
                                className="
                                    shrink-0
                                    rounded-lg
                                    px-2
                                    py-2
                                    text-sm
                                    font-semibold
                                    text-[#7a1625]
                                    transition

                                    hover:bg-[#fff0dc]
                                    active:scale-[0.98]
                                "
                            >
                                <T text="Clear cart" /></button>
                        )}

                </div>


                {cartNotice && <p role="alert" className="mt-3 text-sm text-[#7a1625]"><T text={cartNotice}/></p>}

                {isEmpty
                    ? (
                        <div
                            className="
                                mt-6
                            "
                        >
                            <EmptyCart />
                        </div>
                    )
                    : (
                        <>

                            {inPlaceBranchSwitch && branch && !cartMatchesSelectedBranch &&
                                <BranchConflictReview branchId={branch.id} items={items} snapshot={snapshot} removeItem={handleRemoveItem} clearCart={clearCart} />}

                            {(pickupCheck.error || pickupCheck.selectionUnavailable || pickupCheck.items?.some(item => !item.available)) &&
                                <PickupContext check={pickupCheck} cart />}

                            <div
                                className={`
                                    mt-4
                                    rounded-2xl
                                    border
                                    p-4

                                    ${
                                        cartMatchesSelectedBranch
                                            ? "border-[#eadfd6] bg-white"
                                            : "border-[#e5b768] bg-[#fff7e8]"
                                    }
                                `}
                            >

                                <div
                                    className="
                                        flex
                                        min-w-0
                                        items-start
                                        justify-between
                                        gap-4
                                    "
                                >

                                    <div
                                        className="
                                            min-w-0
                                        "
                                    >

                                        <p
                                            className="
                                                text-[10px]
                                                font-semibold
                                                uppercase
                                                tracking-[0.12em]
                                                text-[#c88a20]
                                            "
                                        >
                                            <T text="Selected pickup branch" /></p>


                                        <p
                                            className="
                                                mt-1
                                                truncate
                                                text-sm
                                                font-bold
                                                text-[#241715]
                                            "
                                        >
                                            {
                                                branch
                                                    ? branch.name
                                                    : "No branch selected"
                                            }
                                        </p>


                                        {branch?.address
                                            && (
                                                <p
                                                    className="
                                                        mt-1
                                                        line-clamp-2
                                                        text-xs
                                                        leading-5
                                                        text-[#756763]
                                                    "
                                                >
                                                    {branch.address}
                                                </p>
                                            )}

                                    </div>


                                    {!cartMatchesSelectedBranch && <Link
                                        href="/branches"
                                        className="
                                            shrink-0
                                            text-sm
                                            font-semibold
                                            text-[#7a1625]
                                            hover:underline
                                        "
                                    >
                                        <T text="Change" /><LinkFeedback /></Link>}

                                </div>


                                {!cartMatchesSelectedBranch
                                    && (
                                        <div
                                            className="
                                                mt-4
                                                rounded-xl
                                                bg-white/70
                                                px-3
                                                py-3
                                            "
                                        >

                                            <p
                                                className="
                                                    text-sm
                                                    font-bold
                                                    text-[#7a1625]
                                                "
                                            >
                                                <T text="Cart branch mismatch" /></p>


                                            <p
                                                className="
                                                    mt-1
                                                    text-xs
                                                    leading-5
                                                    text-[#756763]
                                                "
                                            >
                                                <T text="These cart items belong to another pickup branch. Select the matching branch before continuing, or clear the cart and start a new order from this branch." /></p>

                                        </div>
                                    )}

                            </div>


                            <div
                                className="
                                    mt-6
                                    grid
                                    min-w-0
                                    gap-6
                                    lg:grid-cols-[minmax(0,1fr)_360px]
                                "
                            >

                                <div
                                    className="
                                        min-w-0
                                        space-y-4
                                    "
                                >

                                    <MealCartSummary/>
                                    {
                                        standaloneCartItems({items,meals}).map(
                                            item => (
                                                <CartItem
                                                    refined={features?.contextualStorefrontV2 === true}
                                                    key={
                                                        item.product.id
                                                    }
                                                    item={
                                                        item
                                                    }
                                                    onIncrease={
                                                        increaseQuantity
                                                    }
                                                    onDecrease={
                                                        decreaseQuantity
                                                    }
                                                    onChangeWeight={
                                                        selected => setWeightItem({...selected,snapshot})
                                                    }
                                                    onRemove={
                                                        handleRemoveItem
                                                    }
                                                />
                                            )
                                        )
                                    }


                                    <Link
                                        href="/menu"
                                        className="
                                            inline-flex
                                            min-h-11
                                            items-center
                                            text-sm
                                            font-semibold
                                            text-[#7a1625]
                                            hover:underline
                                        "
                                    >
                                        <T text="← Add more items" /><LinkFeedback /></Link>

                                </div>


                                <div
                                    className="
                                        min-w-0
                                        lg:sticky
                                        lg:top-24
                                        lg:self-start
                                    "
                                >

                                    <CartSummary
                                        refined={features?.contextualStorefrontV2 === true}
                                        itemCount={
                                            itemCount
                                        }
                                        subtotal={
                                            subtotal
                                        }
                                        canContinue={cartMatchesSelectedBranch && (features?.accessibleOrderingV2 !== true || online)}
                                        onContinue={
                                            handleContinue
                                        }
                                    />

                                </div>

                            </div>

                        </>
                    )}

            </section>

            {features?.accessibleOrderingV2 === true && !online && !isEmpty && <p role="alert" className="mx-auto max-w-[1180px] px-4 pb-3 text-sm text-[#7a1625]"><T text="Your cart is saved. Reconnect before choosing a pickup time." /></p>}

            {features?.accessibleOrderingV2 === true && !isEmpty && <div className="fixed inset-x-0 bottom-[env(safe-area-inset-bottom)] z-40 border-t border-[#eadfd6] bg-white p-3 shadow-[0_-6px_20px_rgba(60,30,20,0.12)] lg:hidden">
                <div className="mx-auto flex max-w-lg items-center gap-3">
                    <p className="min-w-0 flex-1 text-sm font-semibold text-[#241715]">{!online ? "Reconnect to continue" : !cartMatchesSelectedBranch ? "Choose your cart’s shop" : `${itemCount} items · ${new Intl.NumberFormat("en-IN", {style: "currency", currency: "INR", maximumFractionDigits: 2}).format(subtotal)} estimate`}</p>
                    <button type="button" disabled={!cartMatchesSelectedBranch || !online} onClick={handleContinue}
                        className="min-h-12 rounded-xl bg-[#7a1625] px-4 font-bold text-white disabled:opacity-50"><T text="Choose pickup" /></button>
                </div>
            </div>}


            {weightItem
                && (
                    <WeightSelectorSheet
                        key={`${weightItem.product.id}-${weightItem.weightGrams ?? "minimum"}`}
                        product={
                            weightItem.product
                        }
                        currentWeightGrams={
                            weightItem.weightGrams
                            ?? weightItem.product.minimumWeightGrams
                            ?? 250
                        }
                        onClose={
                            () =>
                                setWeightItem(
                                    null
                                )
                        }
                        onConfirm={
                            (
                                product,
                                weightGrams
                            ) => {

                                const updated = setItemWeight(product.id, weightGrams, weightItem.snapshot);
                                setCartNotice(updated ? null : "Your cart changed. Review it and try again.");


                                setWeightItem(
                                    null
                                );
                            }
                        }
                    />
                )}

        </AppShell>
    );
}
