"use client";
import {useState} from "react";
import {useRouter} from "next/navigation";
import {readCheckoutClaim,releaseCheckout} from "@/lib/checkoutClaim";
import {apiClient} from "@/services/apiClient";
import {recoverDeliveryOrder,retireDeliveryOrder} from "@/services/deliveryCheckoutApi";
import {T} from "@/lib/language";
import type {PendingOrderSession} from "@/types/pendingOrder";
import {getPendingOrderSnapshot,parsePendingOrder,savePendingOrder} from "@/lib/pendingOrderStorage";

/** Explicitly resolves a closed tab's opaque checkout reference at the server before releasing it. */
export default function CheckoutRecoveryAction({message,onRecovered}:{message:string|null|undefined;onRecovered:()=>void}){
    const router=useRouter();
    const [busy,setBusy]=useState(false),[status,setStatus]=useState("");
    if (!message?.includes("Another Gokul window has an unresolved checkout")) return null;
    async function recover(){
        if(busy)return;
        setBusy(true);setStatus("");
        try{
            const pending=parsePendingOrder(getPendingOrderSnapshot());
            if(pending){router.push("/orders/"+encodeURIComponent(pending.orderNumber));return;}
            const claim=await readCheckoutClaim();
            if(!claim){onRecovered();return;}
            if(claim.mode==="pickup"){
                const result=await apiClient<{orderNumber:string|null;retired:boolean;pending?:Omit<PendingOrderSession,"cartFingerprint">|null}>("/api/orders/checkout-recovery",{
                    method:"POST",headers:{"Idempotency-Key":claim.key},credentials:"include",signal:AbortSignal.timeout(15000)
                });
                if(!result.retired&&!result.orderNumber)throw new Error("Checkout could not be confirmed.");
                if(result.pending)savePendingOrder({...result.pending,cartFingerprint:"recovered:"+result.pending.orderNumber,priceReviewRequired:true,offerRecheckRequired:true});
                await releaseCheckout(claim.key);
                if(result.orderNumber){router.push("/orders/"+encodeURIComponent(result.orderNumber));return;}
            } else {
                if(!claim.releaseKey||!claim.proof)throw new Error("Return to the original delivery window or contact the shop to recover this reservation.");
                const result=await recoverDeliveryOrder(claim.key,claim.releaseKey);
                if(result){
                    if(result.orderStatus==="PENDING_PAYMENT"&&!result.reservationExpired)savePendingOrder({orderId:result.id,orderNumber:result.orderNumber,orderStatus:result.orderStatus,branchId:result.branchId,pickupSlotId:null,fulfillmentType:"DELIVERY",totalAmount:result.totalAmount,reservationExpiresAt:result.reservationExpiresAt,createdAt:result.createdAt,cartFingerprint:"recovered:"+result.orderNumber,priceReviewRequired:true});
                    await releaseCheckout(claim.key);router.push("/orders/"+encodeURIComponent(result.orderNumber));return;}
                await retireDeliveryOrder(claim.key,claim.releaseKey,claim.proof);
                await releaseCheckout(claim.key);
            }
            onRecovered();
        }catch(error){setStatus(error instanceof Error?error.message:"Could not confirm the previous checkout. Retry after signing in.");}
        finally{setBusy(false);}
    }
    return <div className="mt-3 space-y-2"><p className="text-sm"><T text="If the original window is closed, check the previous order before trying again. This will retire an uncompleted reservation attempt."/></p><button type="button" disabled={busy} onClick={()=>void recover()} className="min-h-11 rounded-xl border border-[#7a1625] px-4 text-sm font-semibold text-[#7a1625] disabled:opacity-50"><T text={busy?"Checking previous checkout…":"Recover previous checkout"}/></button>{status&&<p role="alert" className="text-sm">{status}</p>}</div>;
}
