"use client";
import {checkoutIdentityGeneration} from "@/lib/checkoutAccount";
import {markReservationRecheck} from "@/lib/pendingOrderStorage";
import {CheckoutSavingsUncertainError,CheckoutUpdateUncertainError} from "@/lib/checkoutRefresh";
import {adjustCartItems} from "@/lib/cartMeals";
import {availabilityItems} from "@/services/availabilityApi";
import OrderRewards from "./OrderRewards";
import OfferChoiceDialog from "./OfferChoiceDialog";
import type {RewardCheckout} from "@/services/loyaltyApi";
import {T,useTranslation} from "@/lib/language";
import CheckoutAdjustmentDialog from "./CheckoutAdjustmentDialog";
import type {CartItem} from "@/types/cart";
import type {PickupSelection} from "@/types/pickup";
import CheckoutMobileAction from "./CheckoutMobileAction";
import {usefulRebateTarget} from "@/lib/pickupAddOnRebate";
import {getCartSnapshot,getCartRevision,ensureCartRevision,parseCart,saveCart} from "@/lib/cartStorage";
import {getStoredBranchSnapshot} from "@/lib/branchStorage";
import {getCustomerSnapshot,getPickupSlotSnapshot,parseCustomerDetails,parsePickupSlot,savePickupSlot} from "@/lib/checkoutStorage";
import {previewCheckoutQuote,updatePendingCheckout} from "@/services/orderApi";
import {apiClient} from "@/services/apiClient";
import PickupAddOns from "@/components/checkout/PickupAddOns";
import {useStorefrontFeatures} from "@/hooks/useStorefrontFeatures";

import {
    useEffect,
    useMemo,
    useState,
    useSyncExternalStore
} from "react";

import {
    useRouter
} from "next/navigation";

import {
    useCart
} from "@/hooks/useCart";

import {
    useReservationCountdown
} from "@/hooks/useReservationCountdown";

import {
    createCartFingerprint
} from "@/lib/cartFingerprint";

import {
    clearPendingOrder,
    getPendingOrderSnapshot,
    getServerPendingOrderSnapshot,
    parsePendingOrder,
    savePendingOrder,
    subscribeToPendingOrder
} from "@/lib/pendingOrderStorage";

import {
    clearPickupSlot
} from "@/lib/checkoutStorage";

import {
    getCustomerOrder
} from "@/services/orderApi";

import {
    applyRebate,
    getAvailableRebates,
    removeRebate
} from "@/services/rebateApi";

import type {
    AppliedRebateResponse,
    AvailableRebateResponse
} from "@/types/rebate";

import type {
    CustomerOrderResponse
} from "@/types/order";


interface CheckoutOffersPanelProps {
    reviewRequired?:boolean;
    onCartMutationBusy?: (busy:boolean)=>void;
    onUpdateError?: (message:string)=>void;
    onRefreshRequiredChange?: (required:boolean)=>void;

    orderNumber:
        string;
}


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
                2
        }
    ).format(
        amount
    );
}


function getRebateTypeLabel(
    rebate: AvailableRebateResponse
): string {

    switch (
        rebate.rebateType
    ) {

        case "PERCENTAGE":
            return "Percentage offer";

        case "FIXED_AMOUNT":
            return "Fixed saving";

        case "SLAB":
            return "Spend & save";

        default:
            return "Special offer";
    }
}


function padSeconds(
    value: number
): string {

    return value
        .toString()
        .padStart(
            2,
            "0"
        );
}


export default function CheckoutOffersPanel({
    orderNumber, onCartMutationBusy, onUpdateError, onRefreshRequiredChange, reviewRequired=false
}: CheckoutOffersPanelProps) {
    const translate = useTranslation();
    const [navigating,setNavigating]=useState(false);

    const features=useStorefrontFeatures();
    const [savingsBusy,setSavingsBusy]=useState(false),[offerPopup,setOfferPopup]=useState(false);
    const [addonBusy,setAddonBusy]=useState(false);
    const [priceReviewRequired,setPriceReviewRequired]=useState(reviewRequired);
    const [totalChanged,setTotalChanged]=useState(reviewRequired);
    const [refreshFailed,setRefreshFailed]=useState(false);
    const [savingsUncertain,setSavingsUncertain]=useState(false);
    const [spendTargets,setSpendTargets]=useState<AvailableRebateResponse[]>([]);
    useEffect(()=>{const c=new AbortController();apiClient<AvailableRebateResponse[]>(`/api/orders/${encodeURIComponent(orderNumber)}/rebate-spend-targets`,{credentials:"include",signal:c.signal}).then(setSpendTargets).catch(()=>{});return()=>c.abort();},[orderNumber]);
    const router =
        useRouter();


    const {
        items, mealNotice, branchId: cartBranchId
    } =
        useCart();


    const pendingOrderSnapshot =
        useSyncExternalStore(
            subscribeToPendingOrder,
            getPendingOrderSnapshot,
            getServerPendingOrderSnapshot
        );


    const pendingOrder =
        useMemo(
            () =>
                parsePendingOrder(
                    pendingOrderSnapshot
                ),
            [
                pendingOrderSnapshot
            ]
        );


    const savingsRecheckRequired=savingsUncertain||pendingOrder?.offerRecheckRequired===true;
    const reservationRecheckRequired=pendingOrder?.reservationRecheckRequired===true||(refreshFailed&&!savingsRecheckRequired);
    const needsPriceReview=priceReviewRequired||pendingOrder?.priceReviewRequired===true;

    const currentCartFingerprint =
        useMemo(
            () =>
                createCartFingerprint(
                    items
                ),
            [
                items
            ]
        );


    const cartChanged =
        Boolean(
            pendingOrder
            &&
            pendingOrder.orderNumber ===
                orderNumber
            &&
            pendingOrder.cartFingerprint !==
                currentCartFingerprint
            && !addonBusy
        );


    const {
        remainingSeconds,
        expired:
            reservationExpired,
        minutes:
            reservationMinutes,
        seconds:
            reservationSeconds
    } =
        useReservationCountdown(
            pendingOrder
                ?.reservationExpiresAt
        );


    const reservationRunningLow =
        !reservationExpired
        &&
        remainingSeconds > 0
        &&
        remainingSeconds <=
            5 * 60;


    const [
        rebates,
        setRebates
    ] =
        useState<
            AvailableRebateResponse[]
        >(
            []
        );


    const [
        appliedRebate,
        setAppliedRebate
    ] =
        useState<
            AppliedRebateResponse
            | null
        >(
            null
        );


    const [
        loading,
        setLoading
    ] =
        useState(
            false
        );


    const [
        offersLoadedSuccessfully,
        setOffersLoadedSuccessfully
    ] =
        useState(
            false
        );


    const [
        applyingCode,
        setApplyingCode
    ] =
        useState<
            string
            | null
        >(
            null
        );


    const [
        removing,
        setRemoving
    ] =
        useState(
            false
        );


    const [
        exclusiveCode,
        setExclusiveCode
    ] =
        useState(
            ""
        );


    const [
        error,
        setError
    ] =
        useState<
            string
            | null
        >(
            null
        );


    const [
        errorSource,
        setErrorSource
    ] =
        useState<
            "offers"
            | "code"
            | "general"
            | null
        >(
            null
        );


    const [
        successMessage,
        setSuccessMessage
    ] =
        useState<
            string
            | null
        >(
            null
        );


    const [
        orderSummary,
        setOrderSummary
    ] =
        useState<
            CustomerOrderResponse
            | null
        >(
            null
        );


    const [
        reservationReleaseReady,
        setReservationReleaseReady
    ] =
        useState(
            false
        );


    const [
        reservationReleaseError,
        setReservationReleaseError
    ] =
        useState<
            string
            | null
        >(
            null
        );


    useEffect(
        () => {

            if (
                !pendingOrder
                ||
                pendingOrder.orderNumber !==
                    orderNumber
            ) {

                return;
            }


            const controller =
                new AbortController();


            async function loadOrderSummary() {

                try {

                    const response =
                        await getCustomerOrder(
                            orderNumber,
                            controller.signal
                        );


                    if (controller.signal.aborted) return;
                    setOrderSummary(
                        response
                    );

                } catch (exception) {

                    if (
                        exception instanceof DOMException
                        &&
                        exception.name === "AbortError"
                    ) {

                        return;
                    }


                    console.error(
                        "Unable to refresh final order price:",
                        exception
                    );


                    setError(
                        exception instanceof Error
                            ? exception.message
                            : "Unable to refresh your final price."
                    );


                    setErrorSource(
                        "general"
                    );
                }
            }


            void loadOrderSummary();


            return () => {

                controller.abort();
            };

        },
        [
            orderNumber,
            pendingOrder
        ]
    );


    useEffect(
        () => {

            if (
                !reservationExpired
                ||
                !pendingOrder
                ||
                pendingOrder.orderNumber !==
                    orderNumber
            ) {

                return;
            }


            let cancelled =
                false;

            let retryTimer:
                number
                | null =
                null;


            async function checkReservationRelease():
                Promise<void> {

                try {

                    const response =
                        await getCustomerOrder(
                            orderNumber
                        );


                    if (cancelled) {
                        return;
                    }


                    if (
                        response.orderStatus !==
                            "PENDING_PAYMENT"
                    ) {

                        setReservationReleaseReady(
                            true
                        );

                        setReservationReleaseError(
                            null
                        );

                        return;
                    }


                    retryTimer =
                        window.setTimeout(
                            () => {

                                void checkReservationRelease();
                            },
                            2000
                        );

                } catch (exception) {

                    if (cancelled) {
                        return;
                    }


                    console.error(
                        "Unable to confirm reservation release:",
                        exception
                    );


                    setReservationReleaseError(
                        "We could not confirm that the old pickup time has been released. Please try again shortly."
                    );
                }
            }


            void checkReservationRelease();


            return () => {

                cancelled =
                    true;


                if (
                    retryTimer !==
                        null
                ) {

                    window.clearTimeout(
                        retryTimer
                    );
                }
            };

        },
        [
            orderNumber,
            pendingOrder,
            reservationExpired
        ]
    );


    async function handleFindOffers() {
        if(addonBusy||savingsBusy)return;

        if (
            loading
            ||
            applyingCode
            ||
            removing
            ||
            reservationExpired
            ||
            cartChanged
            ||
            !pendingOrder
            ||
            pendingOrder.orderNumber !==
                orderNumber
        ) {

            return;
        }


        setLoading(
            true
        );


        setOffersLoadedSuccessfully(
            false
        );


        setError(
            null
        );


        setErrorSource(
            null
        );


        setSuccessMessage(
            null
        );


        try {

            const response =
                await getAvailableRebates(
                    orderNumber
                );


            setRebates(
                response
            );


            setOffersLoadedSuccessfully(
                true
            );

        } catch (exception) {

            console.error(
                "Unable to load available offers:",
                exception
            );


            setRebates(
                []
            );


            setOffersLoadedSuccessfully(
                false
            );


            setError(
                exception instanceof Error
                    ? exception.message
                    : "Unable to check available offers."
            );


            setErrorSource(
                "offers"
            );

        } finally {

            setLoading(
                false
            );
        }
    }


    function updatePendingOrderTotal(
        totalAmount: number, reviewedRevision?:string
    ) {

        const live=parsePendingOrder(getPendingOrderSnapshot());
        if(!live || live.orderNumber!==orderNumber)return;
        // An offer response may have been delayed behind a reservation update.
        // Never restore an old snapshot or clear another tab's recheck flag.
        if(pendingOrderSnapshot!==getPendingOrderSnapshot()){
            markReservationRecheck(checkoutIdentityGeneration(),orderNumber);
            return;
        }
        savePendingOrder({...live,totalAmount,reviewedRevision:live.reviewedRevision?reviewedRevision??live.reviewedRevision:undefined});

    }


    async function applyCode(
        code: string,
        source:
            "public"
            | "exclusive"
    ) {

        if(addonBusy||savingsBusy)return;
        const normalizedCode =
            code
                .trim()
                .toUpperCase();


        if (
            !normalizedCode
            ||
            applyingCode
            ||
            removing
            ||
            reservationExpired
            ||
            cartChanged
        ) {

            return;
        }


        setApplyingCode(
            normalizedCode
        );


        setError(
            null
        );


        setErrorSource(
            null
        );


        setSuccessMessage(
            null
        );


        try {

            const response =
                await applyRebate(orderNumber,normalizedCode,undefined,pendingOrder?.reviewedRevision);


            setAppliedRebate(
                response
            );


            updatePendingOrderTotal(
                response.totalAmount,response.updatedAt
            );


            setOrderSummary(
                current =>
                    current
                        ? {
                            ...current,

                            paymentFee:response.paymentFee??current.paymentFee,
                            paymentFeeTax:response.paymentFeeTax??current.paymentFeeTax,
                            paymentFeeRate:response.paymentFeeRate??current.paymentFeeRate,
                            totalAmount:
                                response.totalAmount
                        }
                        : current
            );


            setExclusiveCode(
                source === "exclusive"
                    ? response.rebateCode
                        ?? normalizedCode
                    : ""
            );


            setSuccessMessage(
                `${response.rebateCode ?? normalizedCode} applied. You saved ${formatCurrency(
                    response.rebateAmount
                )}.`
            );

        } catch (exception) {

            if(exception instanceof CheckoutSavingsUncertainError)requireSavingsRecheck();
            console.error(
                "Unable to apply offer code:",
                exception
            );


            setError(
                exception instanceof Error
                    ? exception.message
                    : "This offer code could not be applied."
            );


            setErrorSource(
                "code"
            );

        } finally {

            setApplyingCode(
                null
            );
        }
    }


    async function handleRemove() {
        if(addonBusy||savingsBusy)return;

        if (
            removing
            ||
            applyingCode
            ||
            reservationExpired
            ||
            cartChanged
        ) {

            return;
        }


        setRemoving(
            true
        );


        setError(
            null
        );


        setErrorSource(
            null
        );


        setSuccessMessage(
            null
        );


        try {

            const response =
                await removeRebate(orderNumber,undefined,pendingOrder?.reviewedRevision);


            setAppliedRebate(
                null
            );


            setExclusiveCode(
                ""
            );


            updatePendingOrderTotal(
                response.totalAmount,response.updatedAt
            );


            setOrderSummary(
                current =>
                    current
                        ? {
                            ...current,

                            paymentFee:response.paymentFee??current.paymentFee,
                            paymentFeeTax:response.paymentFeeTax??current.paymentFeeTax,
                            paymentFeeRate:response.paymentFeeRate??current.paymentFeeRate,
                            totalAmount:
                                response.totalAmount
                        }
                        : current
            );


            setSuccessMessage(
                "Offer removed. Your final price has been updated."
            );

        } catch (exception) {

            if(exception instanceof CheckoutSavingsUncertainError)requireSavingsRecheck();
            console.error(
                "Unable to remove applied offer:",
                exception
            );


            setError(
                exception instanceof Error
                    ? exception.message
                    : "Unable to remove this offer."
            );


            setErrorSource(
                "general"
            );

        } finally {

            setRemoving(
                false
            );
        }
    }


    function handleRetry() {

        void handleFindOffers();
    }


    function handleContinueToPayment() {
        if(savingsBusy)return;
        const liveReservation=parsePendingOrder(getPendingOrderSnapshot());
        if(liveReservation?.orderNumber!==orderNumber || liveReservation.reservationRecheckRequired)return;
        if(navigating || addonBusy || needsPriceReview || reservationRecheckRequired || savingsRecheckRequired || applyingCode || removing)return;

        if (
            !pendingOrder
            ||
            pendingOrder.orderNumber !==
                orderNumber
        ) {

            setError(
                "No pending checkout was found for this order."
            );


            setErrorSource(
                "general"
            );

            return;
        }


        if (
            reservationExpired
        ) {

            setError(
                translate("Your pickup reservation has expired. Please choose a pickup slot again.")
            );


            setErrorSource(
                "general"
            );

            return;
        }


        if (
            cartChanged
        ) {

            setError(
                translate("Your cart has changed. Review the updated cart before payment.")
            );


            setErrorSource(
                "general"
            );

            return;
        }


        if (
            applyingCode
            ||
            removing
        ) {

            return;
        }


        setNavigating(true);
        router.push(
            `/checkout/payment/${encodeURIComponent(
                orderNumber
            )}`
        );
    }


    function handleChooseNewPickupTime() {

        if (
            !reservationReleaseReady
        ) {

            return;
        }


        clearPendingOrder();

        clearPickupSlot();


        router.push(
            "/checkout/pickup"
        );
    }


    function requireSavingsRecheck(){
        const saved=parsePendingOrder(getPendingOrderSnapshot());
        if(saved?.orderNumber===orderNumber)savePendingOrder({...saved,offerRecheckRequired:true,priceReviewRequired:true});
        setSavingsUncertain(true);setRefreshFailed(true);setPriceReviewRequired(true);setTotalChanged(true);setAppliedRebate(null);
        onRefreshRequiredChange?.(true);
    }
    async function recoverSavingsTotal(){
        const signal=AbortSignal.timeout(15000),snapshot=getPendingOrderSnapshot();
        try{
            const summary=await getCustomerOrder(orderNumber,signal);
            if(getPendingOrderSnapshot()!==snapshot)throw new Error("Your reservation changed elsewhere. Check it again.");
            if(summary.orderStatus!=="PENDING_PAYMENT"||summary.paymentStatus!==null)throw new Error("This order has a payment attempt or has changed. Review its payment status before continuing.");
            const saved=parsePendingOrder(snapshot);
            if(!saved||saved.orderNumber!==orderNumber)throw new Error("No pending checkout was found. Review your orders.");
            if(summary.updatedAt&&saved.reviewedRevision!==summary.updatedAt){
                markReservationRecheck(checkoutIdentityGeneration(),orderNumber);
                throw new CheckoutUpdateUncertainError("Your reservation revision changed. Recheck the current cart and total.");
            }
            setOrderSummary(summary);setAppliedRebate(null);
            savePendingOrder({...saved,totalAmount:summary.totalAmount,reviewedRevision:summary.updatedAt,offerRecheckRequired:false,priceReviewRequired:true});
            setSavingsUncertain(false);setRefreshFailed(false);setTotalChanged(true);setPriceReviewRequired(true);
            setError(null);setErrorSource(null);onRefreshRequiredChange?.(false);
            setSuccessMessage("Reserved total recovered. Review the confirmed amount before payment.");
            // Offer discovery is optional; a failed read cannot replace the confirmed total.
            const offers=await getAvailableRebates(orderNumber,signal).catch(()=>null);
            if(offers&&parsePendingOrder(getPendingOrderSnapshot())?.orderNumber===orderNumber){setRebates(offers);setOffersLoadedSuccessfully(true);}
        }catch(error){setRefreshFailed(true);setError(error instanceof Error?error.message:"Could not recover the reserved total. Try again.");setErrorSource("general");throw error;}
    }
    function confirmPriceReview(checked:boolean){
        if(reservationRecheckRequired||savingsRecheckRequired)return;
        setTotalChanged(true);
        setPriceReviewRequired(!checked);
        const saved=parsePendingOrder(getPendingOrderSnapshot());
        if(saved?.orderNumber===orderNumber&&!saved.reservationRecheckRequired)savePendingOrder({...saved,priceReviewRequired:!checked});
    }

    async function savingsChanged(result:RewardCheckout){
        if(result.offer){setAppliedRebate(result.offer);updatePendingOrderTotal(result.offer.totalAmount,result.offer.updatedAt);}
        setPriceReviewRequired(true);setTotalChanged(true);
        try{const signal=AbortSignal.timeout(15000);const [summary,offers]=await Promise.all([getCustomerOrder(orderNumber,signal),getAvailableRebates(orderNumber,signal)]);setOrderSummary(summary);setRebates(offers);setOffersLoadedSuccessfully(true);setRefreshFailed(false);}catch{setRefreshFailed(true);throw new Error("Savings were updated. Reload this checkout to review the confirmed total before payment.");}
    }
    async function chooseOffer(code:string){
        if(savingsBusy||addonBusy)throw new Error("Wait for the current checkout check.");
        setSavingsBusy(true);
        try{const response=await applyRebate(orderNumber,code,undefined,pendingOrder?.reviewedRevision);setAppliedRebate(response);updatePendingOrderTotal(response.totalAmount,response.updatedAt);setOrderSummary(current=>current?{...current,totalAmount:response.totalAmount,paymentFee:response.paymentFee??current.paymentFee,paymentFeeTax:response.paymentFeeTax??current.paymentFeeTax}:current);}catch(error){if(error instanceof CheckoutSavingsUncertainError)requireSavingsRecheck();throw error;}finally{setSavingsBusy(false);}
    }
    const [adjusting,setAdjusting]=useState(false);
    async function refreshAfterAddition(changedItems?:CartItem[],changedPickup?:PickupSelection, signal:AbortSignal=AbortSignal.timeout(15000)) {
        setTotalChanged(true);setPriceReviewRequired(true);setAppliedRebate(null);setSuccessMessage(null);
        const generation=checkoutIdentityGeneration(),reservationSnapshot=getPendingOrderSnapshot();
        const cartSnapshot=ensureCartRevision(), pickupSnapshot=getPickupSlotSnapshot(), branchSnapshot=getStoredBranchSnapshot();
        const storedCart=parseCart(cartSnapshot),pickup=changedPickup??parsePickupSlot(pickupSnapshot),customer=parseCustomerDetails(getCustomerSnapshot());
        const saved=parsePendingOrder(getPendingOrderSnapshot());
        const unchanged=()=>checkoutIdentityGeneration()===generation&&reservationSnapshot===getPendingOrderSnapshot()&&cartSnapshot===getCartSnapshot()&&pickupSnapshot===getPickupSlotSnapshot()&&branchSnapshot===getStoredBranchSnapshot()&&parsePendingOrder(getPendingOrderSnapshot())?.orderNumber===orderNumber;
        let updateStarted=false,cart=storedCart;
        try {
            cart=changedItems?adjustCartItems(storedCart,storedCart.branchId??-1,changedItems):storedCart;
            if(!saved || saved.orderNumber!==orderNumber || saved.branchId!==cart.branchId || !pickup || !customer || !cart.items.length)throw new Error("Review your cart and pickup details before refreshing the price.");
            const current=await getCustomerOrder(orderNumber,signal);
            if(!unchanged())throw new Error("Your checkout changed. Review it again.");
            if(current.orderStatus!=="PENDING_PAYMENT" || current.paymentStatus!==null)throw new Error("This order has a payment attempt or has changed. Review its payment status before adding items.");
            if((current.items??[]).some(item=>item.mealLabel)&&!storedCart.meals?.length)throw new Error("This reserved meal needs its saved choices. Return to your original cart or cancel this order and rebuild the meal.");
            const request={branchId:saved.branchId,pickupSlotId:pickup.slot.id,pickupType:pickup.pickupType,customerName:customer.name,customerPhone:customer.phone,items:availabilityItems(cart.items,cart)};
            const quote=features?.acceptedCheckoutQuote?await previewCheckoutQuote(request,orderNumber,signal):null;
            if(!unchanged())throw new Error("Your cart or pickup changed during the price check. Review it again.");
            updateStarted=true;
            const updated=await updatePendingCheckout(orderNumber,{pickupSlotId:request.pickupSlotId,pickupType:request.pickupType,items:request.items,quoteToken:quote?.token,expectedUpdatedAt:current.updatedAt},signal);
            if(!unchanged() || updated.orderStatus!=="PENDING_PAYMENT")throw new Error("Your checkout changed. Review the cart before continuing.");
            if(changedItems)saveCart(cart);if(changedPickup)savePickupSlot(changedPickup);
            setOrderSummary({...current,pickupDate:pickup.date,pickupStartTime:pickup.slot.startTime,pickupEndTime:pickup.slot.endTime,pickupType:pickup.pickupType,items:updated.items,subtotal:updated.subtotal,taxAmount:updated.taxAmount,priorityCharge:updated.priorityCharge,convenienceFee:updated.convenienceFee,convenienceFeeTax:updated.convenienceFeeTax,paymentFee:updated.paymentFee,paymentFeeTax:updated.paymentFeeTax,paymentFeeRate:updated.paymentFeeRate,totalAmount:updated.totalAmount,reservationExpiresAt:updated.reservationExpiresAt});
            savePendingOrder({...saved,reservationRecheckRequired:false,offerRecheckRequired:false,priceReviewRequired:true,pickupSlotId:pickup.slot.id,totalAmount:updated.totalAmount,reservationExpiresAt:updated.reservationExpiresAt,cartFingerprint:createCartFingerprint(cart.items),cartRevision:getCartRevision(getCartSnapshot()),reviewedRevision:updated.updatedAt},generation);
            setRefreshFailed(false);onRefreshRequiredChange?.(false);setError(null);setErrorSource(null);
            const [offers,targets]=await Promise.allSettled([getAvailableRebates(orderNumber,signal),apiClient<AvailableRebateResponse[]>(`/api/orders/${encodeURIComponent(orderNumber)}/rebate-spend-targets`,{credentials:"include",signal})]);
            setRebates(offers.status==="fulfilled"?offers.value:[]);setOffersLoadedSuccessfully(offers.status==="fulfilled");
            setSpendTargets(targets.status==="fulfilled"?targets.value:[]);
            setSuccessMessage("Addition checked. Review the updated total and choose any available offer before payment.");
        } catch(cause) {
            if(updateStarted)markReservationRecheck(generation,orderNumber);
            if(checkoutIdentityGeneration()!==generation)throw cause;
            const failure=updateStarted?new CheckoutUpdateUncertainError():cause;
            const message=failure instanceof Error?failure.message:"Could not refresh the price. Review your cart before payment.";
            setRefreshFailed(true);onRefreshRequiredChange?.(true);setRebates([]);setSpendTargets([]);setOffersLoadedSuccessfully(false);setError(message);setErrorSource("general");onUpdateError?.(message);throw failure;
        }
    }

    const displayTotal =
        appliedRebate
            ?.totalAmount
        ??
        orderSummary
            ?.totalAmount
        ??
        pendingOrder
            ?.totalAmount
        ??
        0;


    return (
        <div
            className="
                mt-5
                space-y-4
            "
        >
            {mealNotice&&cartBranchId===pendingOrder?.branchId&&<p role="status" className="rounded-xl border border-amber-200 bg-amber-50 p-3 text-sm text-[#573e27]"><T text={mealNotice}/></p>}
            <div
                className={`
                    rounded-2xl
                    border
                    p-4

                    ${
                        reservationRunningLow
                            ? "border-red-200 bg-red-50"
                            : "border-[#f0d18f] bg-[#fff2d2]"
                    }
                `}
            >

                <div
                    className="
                        flex
                        items-center
                        justify-between
                        gap-4
                    "
                >

                    <div>

                        <p
                            className="
                                text-xs
                                font-bold
                                uppercase
                                tracking-[0.12em]
                                text-[#7a1625]
                            "
                        >
                            <T text="Pickup reserved" /></p>


                        <p
                            className="
                                mt-1
                                text-xs
                                text-[#756763]
                            "
                        >
                            <T text="Complete checkout before the timer ends." /></p>

                    </div>


                    <div
                        className="
                            shrink-0
                            text-right
                        "
                    >

                        <p
                            className={`
                                text-2xl
                                font-extrabold

                                ${
                                    reservationRunningLow
                                        ? "text-red-700"
                                        : "text-[#7a1625]"
                                }
                            `}
                        >
                            {reservationMinutes}:{padSeconds(reservationSeconds)}
                        </p>


                        <p
                            className="
                                text-[9px]
                                font-semibold
                                uppercase
                                tracking-wide
                                text-[#756763]
                            "
                        >
                            <T text="remaining" /></p>

                    </div>

                </div>

            </div>


            {
                reservationExpired
                    ? (
                        <div
                            className="
                                rounded-3xl
                                border
                                border-red-200
                                bg-white
                                p-5
                            "
                        >
                            <p className="font-bold text-red-700">
                                <T text="Pickup reservation expired" /></p>

                            <p className="mt-2 text-sm leading-6 text-[#756763]">
                                <T text="Choose a new pickup time before continuing. Your cart is still available." /></p>

                            {
                                reservationReleaseError
                                && (
                                    <p
                                        role="alert"
                                        className="mt-3 text-sm font-semibold text-red-700"
                                    >
                                        {reservationReleaseError}
                                    </p>
                                )
                            }

                            <button
                                type="button"
                                disabled={
                                    !reservationReleaseReady
                                }
                                onClick={
                                    handleChooseNewPickupTime
                                }
                                className="
                                    mt-4
                                    inline-flex
                                    min-h-11
                                    items-center
                                    rounded-xl
                                    bg-[#7a1625]
                                    px-4
                                    text-sm
                                    font-bold
                                    text-white!

                                    disabled:cursor-wait
                                    disabled:bg-[#c9b9b4]
                                "
                            >
                                {
                                    reservationReleaseReady
                                        ? "Choose New Pickup Time"
                                        : "Releasing old pickup time..."
                                }
                            </button>
                        </div>
                    )
                    : cartChanged
                        ? (
                            <div
                                className="
                                    rounded-3xl
                                    border
                                    border-amber-200
                                    bg-white
                                    p-5
                                "
                            >
                                <p className="font-bold text-[#7a1625]">
                                    <T text="Your cart has changed" /></p>

                                <p className="mt-2 text-sm leading-6 text-[#756763]">{" "}<T text="Review the cart again so this same pending order can be updated before payment." />{" "}</p>

                                <button type="button" onClick={()=>setAdjusting(true)}
                                    className="
                                        mt-4
                                        inline-flex
                                        min-h-11
                                        items-center
                                        text-sm
                                        font-bold
                                        text-[#7a1625]
                                    "
                                >
                                    <T text="Review changes here" /></button>
                            </div>
                        )
                        : (
                            <>
                                {features?.gokulRewards&&<OrderRewards orderNumber={orderNumber} reviewedRevision={pendingOrder?.reviewedRevision} disabled={loading||addonBusy||!!applyingCode||removing||reservationExpired} onBusy={setSavingsBusy} onChanged={savingsChanged}/>}
                                {offersLoadedSuccessfully&&rebates.length>0&&<button type="button" className="checkout-change-offer mb-3" disabled={savingsBusy||loading||!!applyingCode||removing} onClick={()=>setOfferPopup(true)}><T text="Change offer" /></button>}
                                {offerPopup&&<OfferChoiceDialog offers={rebates} selected={appliedRebate?.rebateCode??null} onApply={chooseOffer} onClose={()=>setOfferPopup(false)}/>}
                                <div
                                    className="
                                        rounded-3xl
                                        border
                                        border-[#eadfd6]
                                        bg-white
                                        p-5
                                        shadow-[0_6px_24px_rgba(60,30,20,0.06)]
                                    "
                                >

                                    <div
                                        className="
                                            flex
                                            items-start
                                            justify-between
                                            gap-4
                                        "
                                    >
                                        <div>
                                            <p className="text-xs font-semibold uppercase tracking-[0.12em] text-[#c88a20]">
                                                <T text="Offers & savings" /></p>

                                            <h2 className="mt-1 text-xl font-bold text-[#241715]">
                                                <T text="Save on this order" /></h2>
                                        </div>

                                        {
                                            offersLoadedSuccessfully
                                            &&
                                            rebates.length > 0
                                            && (
                                                <span className="shrink-0 rounded-full bg-[#fff0dc] px-3 py-1 text-xs font-bold text-[#7a1625]">
                                                    {rebates.length}{" "}
                                                    {rebates.length === 1 ? "offer" : "offers"}
                                                </span>
                                            )
                                        }
                                    </div>


                                    {
                                        loading
                                            ? (
                                                <div className="mt-5 space-y-3">
                                                    {[1, 2].map(
                                                        item => (
                                                            <div
                                                                key={item}
                                                                className="h-24 animate-pulse rounded-2xl bg-[#f7f0ea]"
                                                            />
                                                        )
                                                    )}
                                                </div>
                                            )
                                            : !offersLoadedSuccessfully
                                                ? (
                                                    <div
                                                        className="
                                                            mt-5
                                                            rounded-2xl
                                                            border
                                                            border-[#eadfd6]
                                                            bg-[#fffaf3]
                                                            p-4
                                                        "
                                                    >

                                                        <p
                                                            className="
                                                                text-sm
                                                                font-bold
                                                                text-[#241715]
                                                            "
                                                        >
                                                            <T text="See offers available for this order" /></p>


                                                        <p
                                                            className="
                                                                mt-1
                                                                text-xs
                                                                leading-5
                                                                text-[#756763]
                                                            "
                                                        >
                                                            <T text="We'll check the server using your final cart value, branch, pickup type and eligibility." /></p>


                                                        <button
                                                            type="button"
                                                            onClick={
                                                                () =>
                                                                    void handleFindOffers()
                                                            }
                                                            className="
                                                                mt-4
                                                                flex
                                                                min-h-11
                                                                w-full
                                                                items-center
                                                                justify-center
                                                                rounded-xl
                                                                border
                                                                border-[#7a1625]
                                                                bg-white
                                                                px-4
                                                                text-sm
                                                                font-bold
                                                                text-[#7a1625]
                                                                transition

                                                                hover:bg-[#fff0dc]
                                                                active:scale-[0.98]
                                                            "
                                                        >
                                                            <T text="Find available offers" /></button>

                                                    </div>
                                                )
                                                : rebates.length === 0
                                                    ? (
                                                        <div className="mt-5 rounded-2xl bg-[#fffaf3] p-4 text-center">
                                                            <p className="text-sm font-bold text-[#241715]">
                                                                <T text="No public offers available" /></p>
                                                            <p className="mt-1 text-xs leading-5 text-[#756763]">
                                                                <T text="Have a creator, partner or promotional code? You can still enter it below." /></p>
                                                        </div>
                                                    )
                                                    : (
                                                        <div className="mt-5 space-y-3">
                                                            {
                                                                rebates.map(
                                                                    (
                                                                        rebate,
                                                                        index
                                                                    ) => {

                                                                        const isApplied =
                                                                            appliedRebate
                                                                                ?.rebateCode ===
                                                                            rebate.code;

                                                                        const isApplying =
                                                                            applyingCode ===
                                                                            rebate.code;

                                                                        return (
                                                                            <article
                                                                                key={rebate.rebateId}
                                                                                className={`
                                                                                    rounded-2xl
                                                                                    border
                                                                                    p-4

                                                                                    ${
                                                                                        isApplied
                                                                                            ? "border-green-300 bg-green-50/40 ring-1 ring-green-100"
                                                                                            : index === 0
                                                                                                ? "border-[#d9a64d] bg-[#fffdf9]"
                                                                                                : "border-[#eadfd6] bg-white"
                                                                                    }
                                                                                `}
                                                                            >
                                                                                <div className="flex items-start justify-between gap-3">
                                                                                    <div className="min-w-0 flex-1">
                                                                                        <div className="flex flex-wrap items-center gap-2">
                                                                                            <span className="rounded-full bg-[#fff0dc] px-2.5 py-1 text-[10px] font-bold uppercase tracking-wide text-[#7a1625]">
                                                                                                {rebate.code}
                                                                                            </span>

                                                                                            {
                                                                                                index === 0
                                                                                                &&
                                                                                                !isApplied
                                                                                                && (
                                                                                                    <span className="rounded-full bg-green-100 px-2.5 py-1 text-[10px] font-bold uppercase tracking-wide text-green-700">
                                                                                                        <T text="Best saving" /></span>
                                                                                                )
                                                                                            }

                                                                                            {
                                                                                                isApplied
                                                                                                && (
                                                                                                    <span className="rounded-full bg-green-100 px-2.5 py-1 text-[10px] font-bold uppercase tracking-wide text-green-700">
                                                                                                        <T text="Applied ✓" /></span>
                                                                                                )
                                                                                            }
                                                                                        </div>

                                                                                        <p className="mt-3 font-bold text-[#241715]">
                                                                                            {rebate.name}
                                                                                        </p>

                                                                                        {
                                                                                            rebate.description
                                                                                            && (
                                                                                                <p className="mt-1 text-xs leading-5 text-[#756763]">
                                                                                                    {rebate.description}
                                                                                                </p>
                                                                                            )
                                                                                        }

                                                                                        <p className="mt-2 text-xs font-semibold text-[#756763]">
                                                                                            {getRebateTypeLabel(rebate)}
                                                                                        </p>
                                                                                    </div>

                                                                                    <div className="shrink-0 text-right">
                                                                                        <p className="text-[10px] font-semibold uppercase tracking-wide text-[#756763]">
                                                                                            <T text="Save" /></p>
                                                                                        <p className="mt-1 text-lg font-extrabold text-green-700">
                                                                                            {formatCurrency(rebate.rebateAmount)}
                                                                                        </p>
                                                                                    </div>
                                                                                </div>

                                                                                {
                                                                                    usefulRebateTarget([rebate]) !== null
                                                                                    && (
                                                                                        <p className="mt-3 rounded-xl bg-[#fffaf3] px-3 py-2 text-xs leading-5 text-[#756763]">
                                                                                            <T text="Add" />{" "}{formatCurrency(rebate.amountNeededForNextSlab!)} <T text="more to unlock the next saving level." /></p>
                                                                                    )
                                                                                }

                                                                                <button
                                                                                    type="button"
                                                                                    disabled={
                                                                                        Boolean(
                                                                                            addonBusy || applyingCode
                                                                                            ||
                                                                                            removing
                                                                                        )
                                                                                    }
                                                                                    onClick={
                                                                                        () =>
                                                                                            isApplied
                                                                                                ? void handleRemove()
                                                                                                : void applyCode(
                                                                                                    rebate.code,
                                                                                                    "public"
                                                                                                )
                                                                                    }
                                                                                    className={`
                                                                                        mt-4
                                                                                        min-h-11
                                                                                        w-full
                                                                                        rounded-xl
                                                                                        px-4
                                                                                        text-sm
                                                                                        font-bold
                                                                                        transition
                                                                                        disabled:cursor-not-allowed
                                                                                        disabled:opacity-60

                                                                                        ${
                                                                                            isApplied
                                                                                                ? "border border-[#eadfd6] bg-white text-[#7a1625]"
                                                                                                : "bg-[#7a1625] text-white! hover:bg-[#5d0f1b]"
                                                                                        }
                                                                                    `}
                                                                                >
                                                                                    {
                                                                                        isApplying
                                                                                            ? "Applying..."
                                                                                            : isApplied
                                                                                                ? removing
                                                                                                    ? "Removing..."
                                                                                                    : "Remove offer"
                                                                                                : `Apply & save ${formatCurrency(rebate.rebateAmount)}`
                                                                                    }
                                                                                </button>
                                                                            </article>
                                                                        );
                                                                    }
                                                                )
                                                            }
                                                        </div>
                                                    )
                                    }


                                    {features?.pickupAddOns && pendingOrder && orderSummary?.pickupType==="NORMAL" && orderSummary.pickupDate && orderSummary.orderStatus==="PENDING_PAYMENT" && orderSummary.paymentStatus==null && <PickupAddOns branchId={pendingOrder.branchId} date={orderSummary.pickupDate} orderNumber={orderNumber} offers={spendTargets} disabled={loading || reservationExpired || !!applyingCode || removing} onBusy={busy=>{setAddonBusy(busy);onCartMutationBusy?.(busy);}} onAdded={signal=>refreshAfterAddition(undefined,undefined,signal)} onAdjust={()=>setAdjusting(true)}/>}
                                    <div className="mt-5 border-t border-[#eadfd6] pt-5">
                                        <p className="text-sm font-bold text-[#241715]">
                                            <T text="Have a creator or exclusive code?" /></p>

                                        <p className="mt-1 text-xs leading-5 text-[#756763]">
                                            <T text="Enter a code shared by an influencer, partner, event or private campaign." /></p>

                                        <form
                                            onSubmit={
                                                event => {
                                                    event.preventDefault();
                                                    void applyCode(
                                                        exclusiveCode,
                                                        "exclusive"
                                                    );
                                                }
                                            }
                                            className="mt-3 flex min-w-0 gap-2"
                                        >
                                            <input
                                                type="text"
                                                value={exclusiveCode}
                                                onChange={
                                                    event => {

                                                        setExclusiveCode(
                                                            event.target.value
                                                                .toUpperCase()
                                                        );


                                                        if (
                                                            errorSource ===
                                                                "code"
                                                        ) {

                                                            setError(
                                                                null
                                                            );

                                                            setErrorSource(
                                                                null
                                                            );
                                                        }
                                                    }
                                                }
                                                disabled={
                                                    Boolean(
                                                        applyingCode
                                                        ||
                                                        removing
                                                    )
                                                }
                                                autoCapitalize="characters"
                                                autoComplete="off"
                                                placeholder="Enter offer code"
                                                aria-label="Exclusive offer code"
                                                className="
                                                    min-h-12
                                                    min-w-0
                                                    flex-1
                                                    rounded-xl
                                                    border
                                                    border-[#eadfd6]
                                                    bg-[#fffaf3]
                                                    px-4
                                                    text-sm
                                                    font-semibold
                                                    uppercase
                                                    tracking-wide
                                                    text-[#241715]
                                                    outline-none
                                                    focus:border-[#7a1625]
                                                    focus:ring-2
                                                    focus:ring-[#7a1625]/10
                                                "
                                            />

                                            <button
                                                type="submit"
                                                disabled={
                                                    !exclusiveCode.trim()
                                                    ||
                                                    Boolean(
                                                        applyingCode
                                                        ||
                                                        removing
                                                    )
                                                }
                                                className="
                                                    min-h-12
                                                    shrink-0
                                                    rounded-xl
                                                    bg-[#241715]
                                                    px-4
                                                    text-sm
                                                    font-bold
                                                    text-white!
                                                    transition
                                                    disabled:cursor-not-allowed
                                                    disabled:opacity-50
                                                "
                                            >
                                                {
                                                    applyingCode ===
                                                        exclusiveCode
                                                            .trim()
                                                            .toUpperCase()
                                                        ? translate("Checking...")
                                                        : "Apply"
                                                }
                                            </button>
                                        </form>
                                    </div>


                                    {
                                        appliedRebate
                                        && (
                                            <div
                                                role="status"
                                                className="mt-4 rounded-2xl border border-green-200 bg-green-50 p-4"
                                            >
                                                <div className="flex items-start justify-between gap-3">
                                                    <div className="min-w-0">
                                                        <p className="text-xs font-bold uppercase tracking-wide text-green-700">
                                                            <T text="Offer applied ✓" /></p>

                                                        <p className="mt-1 font-bold text-[#241715]">
                                                            {appliedRebate.rebateCode}
                                                        </p>

                                                        {
                                                            appliedRebate.rebateName
                                                            && (
                                                                <p className="mt-1 text-xs text-[#756763]">
                                                                    {appliedRebate.rebateName}
                                                                </p>
                                                            )
                                                        }
                                                    </div>

                                                    <p className="shrink-0 font-extrabold text-green-700">
                                                        -{formatCurrency(appliedRebate.rebateAmount)}
                                                    </p>
                                                </div>

                                                <button
                                                    type="button"
                                                    disabled={
                                                        removing
                                                        ||
                                                        applyingCode !==
                                                            null
                                                    }
                                                    onClick={
                                                        () =>
                                                            void handleRemove()
                                                    }
                                                    className="mt-3 min-h-10 text-sm font-bold text-[#7a1625] disabled:opacity-50"
                                                >
                                                    {
                                                        removing
                                                            ? "Removing..."
                                                            : "Remove offer"
                                                    }
                                                </button>
                                            </div>
                                        )
                                    }


                                    {
                                        successMessage
                                        && (
                                            <div
                                                role="status"
                                                className="mt-4 rounded-xl border border-green-100 bg-green-50 p-3"
                                            >
                                                <p className="text-sm font-semibold text-green-700">
                                                    {successMessage}
                                                </p>
                                            </div>
                                        )
                                    }


                                    {
                                        error
                                        && (
                                            <div
                                                role="alert"
                                                className="mt-4 rounded-xl border border-red-100 bg-red-50 p-3"
                                            >
                                                <p className="text-sm font-semibold text-red-700">
                                                    {translate(error)}
                                                </p>

                                                {
                                                    errorSource ===
                                                        "offers"
                                                    && (
                                                        <button
                                                            type="button"
                                                            onClick={handleRetry}
                                                            className="mt-2 text-xs font-bold text-[#7a1625]"
                                                        >
                                                            <T text="Try checking offers again" /></button>
                                                    )
                                                }
                                            </div>
                                        )
                                    }

                                </div>


                                <div
                                    className="
                                        rounded-3xl
                                        border
                                        border-[#eadfd6]
                                        bg-white
                                        p-5
                                        shadow-[0_6px_24px_rgba(60,30,20,0.06)]
                                    "
                                >
                                    <p className="text-xs font-semibold uppercase tracking-[0.12em] text-[#c88a20]">
                                        <T text="Final price" /></p>

                                    {
                                        orderSummary
                                        && (
                                            <div className="mt-4 space-y-2 text-sm">
                                                <div className="flex items-center justify-between gap-4">
                                                    <span className="text-[#756763]">
                                                        <T text="Items subtotal" /></span>
                                                    <span className="font-semibold text-[#241715]">
                                                        {formatCurrency(orderSummary.subtotal)}
                                                    </span>
                                                </div>

                                                <div className="flex items-center justify-between gap-4">
                                                    <span className="text-[#756763]">
                                                        <T text="GST" /></span>
                                                    <span className="font-semibold text-[#241715]">
                                                        {formatCurrency(orderSummary.taxAmount)}
                                                    </span>
                                                </div>

                                                {(orderSummary.paymentFee??0)>0&&<div className="flex justify-between gap-4"><span><T text="Online payment fee" /> ({orderSummary.paymentFeeRate}%, <T text="tax included" />)</span><span>{formatCurrency(orderSummary.paymentFee??0)}</span></div>}
                                                {(orderSummary.convenienceFee ?? 0)>0 && <div className="flex justify-between gap-4"><span><T text="Convenience fee (tax included)" /></span><span>{formatCurrency(orderSummary.convenienceFee ?? 0)}</span></div>}
                                                {
                                                    orderSummary.priorityCharge >
                                                        0
                                                    && (
                                                        <div className="flex items-center justify-between gap-4">
                                                            <span className="text-[#756763]">
                                                                <T text="Priority pickup" /></span>
                                                            <span className="font-semibold text-[#241715]">
                                                                {formatCurrency(orderSummary.priorityCharge)}
                                                            </span>
                                                        </div>
                                                    )
                                                }

                                                {(orderSummary.loyaltyDiscount ?? 0) > 0 && (
                                                    <div className="flex items-center justify-between gap-4">
                                                        <span className="text-green-700"><T text="Reward saving" /></span>
                                                        <span className="font-bold text-green-700">-{formatCurrency(orderSummary.loyaltyDiscount ?? 0)}</span>
                                                    </div>
                                                )}

                                                {
                                                    appliedRebate
                                                    && (
                                                        <div className="flex items-center justify-between gap-4">
                                                            <span className="text-green-700">
                                                                <T text="Offer saving" /></span>
                                                            <span className="font-bold text-green-700">
                                                                -{formatCurrency(appliedRebate.rebateAmount)}
                                                            </span>
                                                        </div>
                                                    )
                                                }
                                            </div>
                                        )
                                    }

                                    <div className="mt-4 flex items-end justify-between gap-4 border-t border-[#eadfd6] pt-4">
                                        <div>
                                            <p className="text-sm font-semibold text-[#241715]">
                                                <T text="Payable" /></p>
                                            <p className="mt-1 text-xs text-[#756763]">
                                                <T text="Confirmed final amount" /></p>
                                        </div>

                                        <p className="text-2xl font-extrabold text-[#7a1625]">
                                            {formatCurrency(displayTotal)}
                                        </p>
                                    </div>

                                    {(totalChanged||pendingOrder?.priceReviewRequired) && <label className="mt-4 flex min-h-11 items-start gap-3 rounded-xl border border-[#d4e1d9] bg-[#fffaf2] p-3 text-sm text-[#173a37]"><input type="checkbox" className="mt-1 h-5 w-5" disabled={reservationRecheckRequired||savingsRecheckRequired||addonBusy} checked={!needsPriceReview} onChange={e=>confirmPriceReview(e.target.checked)} />{" "}<T text="I have reviewed the updated total and offers." /></label>}
                                    <button
                                        type="button"
                                        disabled={
                                            savingsBusy || navigating || needsPriceReview || savingsRecheckRequired || reservationRecheckRequired || loading || addonBusy
                                            ||
                                            Boolean(
                                                applyingCode
                                                ||
                                                removing
                                            )
                                        }
                                        onClick={handleContinueToPayment}
                                        className="checkout-payment-desktop-action
                                            mt-5
                                            flex
                                            min-h-14
                                            w-full
                                            items-center
                                            justify-center
                                            rounded-xl
                                            bg-[#7a1625]
                                            px-5
                                            text-sm
                                            font-bold
                                            text-white!
                                            transition
                                            hover:bg-[#5d0f1b]
                                            active:scale-[0.98]
                                            disabled:cursor-not-allowed
                                            disabled:bg-[#c9b9b4]
                                        "
                                    >
                                        {navigating?translate("Opening secure payment…"):translate("Continue to Payment")}</button>

                                    <button type="button" disabled={addonBusy} onClick={()=>setAdjusting(true)}

                                        className="
                                            mt-3
                                            flex
                                            min-h-11
                                            items-center
                                            justify-center
                                            text-sm
                                            font-semibold
                                            text-[#7a1625]
                                        "
                                    >
                                        <T text="Adjust quantities or pickup" /></button>
                                </div>

                            </>
                        )
            }

            {(reservationRecheckRequired||savingsRecheckRequired) && !reservationExpired && <button type="button" disabled={addonBusy} className="min-h-12 rounded-xl border px-4 font-semibold" onClick={async()=>{setAddonBusy(true);onCartMutationBusy?.(true);try{if(reservationRecheckRequired)await refreshAfterAddition();else await recoverSavingsTotal();}catch{/* The current-screen error already explains how to retry. */}finally{setAddonBusy(false);onCartMutationBusy?.(false);}}}><T text={reservationRecheckRequired?"Recheck current cart and total":"Recheck reserved total"} /></button>}
            {adjusting && pendingOrder && parsePickupSlot(getPickupSlotSnapshot()) && <CheckoutAdjustmentDialog items={items} pickup={parsePickupSlot(getPickupSlotSnapshot())!} branchId={pendingOrder.branchId} days={features?.futureOrderingDays??30} onClose={()=>setAdjusting(false)} onApply={async(changedItems,changedPickup)=>{setAddonBusy(true);onCartMutationBusy?.(true);try{await refreshAfterAddition(changedItems,changedPickup);}finally{setAddonBusy(false);onCartMutationBusy?.(false);}}}/>}
            {!reservationExpired && !cartChanged && <CheckoutMobileAction label={navigating?translate("Opening secure payment…"):needsPriceReview ? translate("Review updated total") : translate("Continue to payment")} amount={displayTotal} disabled={savingsBusy || navigating || needsPriceReview || savingsRecheckRequired || reservationRecheckRequired || addonBusy || loading || !!applyingCode || removing} onContinue={handleContinueToPayment} />}
        </div>
    );
}
