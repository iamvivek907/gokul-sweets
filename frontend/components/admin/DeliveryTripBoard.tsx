"use client";

import {useEffect, useRef, useState} from "react";
import {adminFetch} from "@/services/adminApi";

type Stop = {orderId: number; orderNumber: string; state: string; sequence: number; eta: number; address: string};
type Trip = {id: string; rider: string; state: string; departure: number; returnAt: number; metres: number; cost: number; payout: number; expiresAt: number; revisionOf?: string | null; stops: Stop[]};
type Proposal = {roadBased: boolean; canOffer: boolean; deferred: number[]; attention: number[]; revisionPossible?: boolean; plan: {
    trips: {riderId: number; stops: {orderId: number; eta: number}[]; departure: number; returnAt: number; metres: number; cost: number; payout: number}[];
    unserved: number[]; candidates: number;
}};
const ist = (value: number) => new Intl.DateTimeFormat("en-IN",{hour:"numeric",minute:"2-digit",timeZone:"Asia/Kolkata"}).format(value*1000);
const money = (value: number) => new Intl.NumberFormat("en-IN",{style:"currency",currency:"INR",maximumFractionDigits:0}).format(value);
const label = (state: string) => state.replaceAll("_"," ").toLowerCase();

export default function DeliveryTripBoard({path,authorization,canDispatch}:{path:string;authorization:string;canDispatch:boolean}) {
    const [trips,setTrips]=useState<Trip[]|null>(null);
    const [proposal,setProposal]=useState<Proposal|null>(null);
    const [message,setMessage]=useState("");
    const [busy,setBusy]=useState(false);
    const scope=useRef<AbortController|null>(null);
    const endpoint=path+"/trips";

    useEffect(()=>{
        const c=new AbortController();scope.current=c;
        let loading=false;
        async function refresh(){
            if(loading||document.visibilityState!=="visible")return;
            loading=true;
            try{
                const response=await adminFetch(endpoint,authorization,{signal:c.signal});
                if(response.status===404)return;
                if(!response.ok)throw new Error("Trip board unavailable.");
                const value=await response.json() as Trip[];
                if(!c.signal.aborted)setTrips(value);
            }catch{if(!c.signal.aborted)setMessage("Trip updates are unavailable. Check the connection.");}
            finally{loading=false;}
        }
        void refresh();const timer=window.setInterval(()=>void refresh(),6000);
        return()=>{c.abort();window.clearInterval(timer);};
    },[endpoint,authorization]);

    async function action(kind:"preview"|"offer"|"dispatch"|"cancel",id?:string){
        const c=scope.current;if(!c||c.signal.aborted||busy)return;
        setBusy(true);setMessage("");
        try{
            const url=endpoint+(kind==="dispatch"?"/"+id+"/dispatch":kind==="cancel"?"/"+id:"/"+kind);
            const response=await adminFetch(url,authorization,{method:kind==="preview"?"GET":kind==="cancel"?"DELETE":"POST",signal:c.signal});
            if(!response.ok)throw new Error("Trip changed or equipment is unavailable. Refresh the plan.");
            if(kind==="preview"){const result=await response.json() as Proposal;if(!c.signal.aborted)setProposal(result);}
            else if(!c.signal.aborted){
                const offered=kind==="offer"?await response.json() as string[]:null;
                if(!c.signal.aborted){setProposal(null);setMessage(offered?(offered.length?offered.length+" trip offer(s) created. Rider responses will appear here.":"No eligible trip could be reserved. Refresh the plan and resolve orders requiring attention."):kind==="cancel"?"Trip released for replanning.":"Trip dispatched.");}
            }
            const refreshed=await adminFetch(endpoint,authorization,{signal:c.signal});
            if(refreshed.ok){const latest=await refreshed.json() as Trip[];if(!c.signal.aborted)setTrips(latest);}
        }catch(error){if(!c.signal.aborted)setMessage(error instanceof Error?error.message:"Could not update trips.");}
        finally{if(!c.signal.aborted)setBusy(false);}
    }
    if(trips===null)return null;
    return <section className="space-y-4 rounded-2xl border border-[#e8ded6] bg-[#fffaf5] p-4 sm:p-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
            <div><h2 className="text-xl font-bold text-[#7a1625]">Delivery trips</h2><p className="text-sm text-stone-700">Group nearby orders by readiness, road distance and rider availability.</p></div>
            <button disabled={busy} onClick={()=>void action("preview")} className="min-h-12 rounded-xl bg-[#7a1625] px-4 font-semibold text-white disabled:opacity-50">Optimize trips</button>
        </div>
        {message&&<p role="status" className="rounded-lg bg-white p-3 text-sm">{message}</p>}
        {proposal&&<div className="rounded-xl border border-[#e8ded6] bg-white p-4">
            <div className="flex items-center justify-between gap-2"><h3 className="font-bold">Proposed trips</h3><span className="text-sm text-stone-700">{proposal.roadBased?"Road routes":"Estimated routes"}</span></div>
            <p className="mt-1 text-sm">{proposal.plan.candidates} feasible routes evaluated</p>
            {proposal.plan.trips.map(trip=><div key={trip.riderId} className="mt-3 border-t pt-3">
                <div className="flex flex-wrap justify-between gap-2"><strong>{trip.stops.length} {trip.stops.length===1?"order":"orders"} · Rider #{trip.riderId}</strong><span>{(trip.metres/1000).toFixed(1)} km · {money(trip.payout)} est. payout</span></div>
                <p className="text-sm text-stone-700">Pickup {ist(trip.departure)} · Return {ist(trip.returnAt)} IST</p>
                <ol className="mt-2 list-decimal pl-5 text-sm">{trip.stops.map(stop=><li key={stop.orderId}>Order #{stop.orderId} · {ist(stop.eta)}</li>)}</ol>
            </div>)}
            {proposal.plan.unserved.length>0&&<p className="mt-3 text-sm font-medium text-[#7a1625]">{proposal.plan.unserved.length} orders need another rider or a later plan.</p>}
            {proposal.attention?.length>0&&<p role="alert" className="mt-3 text-sm font-medium text-[#7a1625]">Orders need supervisor recovery (overdue, holding limit, or missing pin): {proposal.attention.map(id=>"#"+id).join(", ")}. Use the dispatch desk to resolve safely.</p>}
            {proposal.deferred.length>0&&<p className="text-sm">{proposal.deferred.length} orders have a short batching wait.</p>}
            {proposal.revisionPossible&&<p className="mt-2 text-sm">Accepted uncollected trips may be expanded if a safe revised offer is available; the rider must accept again.</p>}
            {!proposal.canOffer&&<p role="status" className="mt-3 text-sm">Road routing must be configured before automatically offering these trips.</p>}
            {canDispatch&&<button disabled={busy||!proposal.canOffer||(!proposal.plan.trips.length&&!proposal.revisionPossible)} onClick={()=>void action("offer")} className="mt-4 min-h-12 w-full rounded-xl bg-[#7a1625] font-semibold text-white disabled:opacity-50">Offer optimized trips</button>}
        </div>}
        {!trips.length&&<p className="rounded-xl border border-dashed p-5 text-center text-sm text-stone-700">No live trip offers or grouped deliveries.</p>}
        <div className="grid gap-3 lg:grid-cols-2">{trips.map(trip=><article key={trip.id} className="rounded-xl border border-[#e8ded6] bg-white p-4 shadow-sm">
            <div className="flex items-start justify-between gap-2"><div><h3 className="font-bold">{trip.rider} · {trip.stops.length} stops</h3><p className="text-sm text-stone-700">{(trip.metres/1000).toFixed(1)} km · {money(trip.payout)} est. payout</p></div><span className="rounded-full bg-[#f7ecdc] px-3 py-1 text-sm font-semibold capitalize text-[#7a1625]">{label(trip.state)}</span></div>
            <p className="mt-3 text-sm">Pickup {ist(trip.departure)} · Return {ist(trip.returnAt)} IST</p>
            {trip.revisionOf&&<p className="text-sm font-semibold">Revised trip · rider reconfirmation required</p>}
            {trip.state==="OFFERED"&&<p className="text-sm">Response by {ist(trip.expiresAt)}</p>}
            <ol className="my-3 space-y-2">{trip.stops.map(stop=><li key={stop.orderId} className="flex gap-3 rounded-lg bg-stone-50 p-3">
                <span className="grid h-8 w-8 shrink-0 place-items-center rounded-full bg-[#7a1625] font-bold text-white">{stop.sequence}</span>
                <div className="min-w-0"><p className="font-semibold">{stop.orderNumber}</p><p className="break-words text-sm text-stone-700">{stop.address}</p><p className="text-sm capitalize">{label(stop.state)} · ETA {ist(stop.eta)}</p></div>
            </li>)}</ol>
            {canDispatch&&["OFFERED","ACCEPTED"].includes(trip.state)&&<button disabled={busy} onClick={()=>void action("cancel",trip.id)} className="mb-2 min-h-11 w-full rounded-xl border border-[#7a1625] font-semibold text-[#7a1625]">Release trip</button>}
            {canDispatch&&trip.state==="ACCEPTED"&&<button disabled={busy||trip.stops.some(stop=>stop.state!=="READY_FOR_DELIVERY")} onClick={()=>void action("dispatch",trip.id)} className="min-h-12 w-full rounded-xl bg-[#7a1625] font-semibold text-white disabled:opacity-50">Confirm all pickups</button>}
        </article>)}</div>
    </section>;
}
