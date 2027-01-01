"use client";

import {useCallback, useEffect, useRef, useState, type FormEvent} from "react";
import {adminFetch} from "@/services/adminApi";

type Stop = {orderId: number; orderNumber: string; state: string; sequence: number; eta: number; address: string; preferredArrival?: string | null};
type Trip = {id: string; rider: string; state: string; departure: number; returnAt: number; liveRoadForecast?: boolean; metres: number; cost: number; payout: number; expiresAt: number; revisionOf?: string | null; stops: Stop[]};
type Rollout = {automated: boolean; schedulerEnabled: boolean};
type Proposal = {roadBased: boolean; canOffer: boolean; deferred: number[]; attention: number[]; revisionPossible?: boolean; plan: {
    trips: {riderId: number; stops: {orderId: number; eta: number}[]; departure: number; returnAt: number; metres: number; cost: number; payout: number}[];
    unserved: number[]; candidates: number;
}};
const ist = (value: number) => new Intl.DateTimeFormat("en-IN",{hour:"numeric",minute:"2-digit",timeZone:"Asia/Kolkata"}).format(value*1000);
const money = (value: number) => new Intl.NumberFormat("en-IN",{style:"currency",currency:"INR",maximumFractionDigits:0}).format(value);
const label = (state: string) => state.replaceAll("_"," ").toLowerCase();

export default function DeliveryTripBoard({path,authorization,canDispatch,canRescue}:{path:string;authorization:string;canDispatch:boolean;canRescue:boolean}) {
    const [trips,setTrips]=useState<Trip[]|null>(null);
    const [proposal,setProposal]=useState<Proposal|null>(null);
    const [message,setMessage]=useState("");
    const [rollout,setRollout]=useState<Rollout>();
    const [rolloutUnavailable,setRolloutUnavailable]=useState(false);
    const rolloutSnapshot=useRef<Rollout | undefined>(undefined);
    const rolloutRead=useRef(0);
    const rolloutWrite=useRef(false);
    const [reviewNote,setReviewNote]=useState("");
    const [busy,setBusy]=useState(false);
    const [rescueTrip,setRescueTrip]=useState<string|null>(null);
    const [tripSearch,setTripSearch]=useState("");
    const [tripPage,setTripPage]=useState(0);
    const scope=useRef<AbortController|null>(null);
    const endpoint=path+"/trips";

    const applyRollout=useCallback((value: Rollout) => {
        if (rolloutSnapshot.current?.automated !== value.automated) setReviewNote("");
        rolloutSnapshot.current=value;
        setRollout(value);
        setRolloutUnavailable(false);
    }, []);

    const refreshRollout=useCallback(async (signal: AbortSignal) => {
        if (rolloutWrite.current || signal.aborted) return;
        const read=++rolloutRead.current;
        try {
            const response=await adminFetch(endpoint+"/rollout",authorization,{signal});
            if (!response.ok) throw new Error();
            const value=await response.json() as Rollout;
            if (typeof value.automated !== "boolean" || typeof value.schedulerEnabled !== "boolean") throw new Error();
            if (!signal.aborted && rolloutRead.current===read) applyRollout(value);
        } catch {
            if (!signal.aborted && rolloutRead.current===read) setRolloutUnavailable(true);
        }
    }, [applyRollout, authorization, endpoint]);

    useEffect(()=>{
        const c=new AbortController();scope.current=c;
        let loading=false;
        async function refresh(){
            if(loading||document.visibilityState!=="visible")return;
            loading=true;
            void refreshRollout(c.signal);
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
        const onVisibility=()=>{if(document.visibilityState==="visible")void refresh();};
        document.addEventListener("visibilitychange",onVisibility);
        return()=>{c.abort();window.clearInterval(timer);document.removeEventListener("visibilitychange",onVisibility);};
    },[endpoint,authorization,refreshRollout]);

    async function action(kind:"preview"|"offer"|"dispatch"|"cancel",id?:string,manifest?:{code:string;orderNumbers:string[]}){
        const c=scope.current;if(!c||c.signal.aborted||busy)return;
        setBusy(true);setMessage("");
        try{
            const url=endpoint+(kind==="dispatch"?"/"+id+"/dispatch":kind==="cancel"?"/"+id:"/"+kind);
            const response=await adminFetch(url,authorization,{
                method:kind==="preview"?"GET":kind==="cancel"?"DELETE":"POST",signal:c.signal,
                ...(manifest ? {headers:{"Content-Type":"application/json"},body:JSON.stringify(manifest)} : {}),
            });
            if(!response.ok){
                if(kind==="dispatch"){
                    const error=await response.json().catch(()=>null) as {message?:string}|null;
                    throw new Error(error?.message || "Pickup not confirmed. Check the current trip and rider code.");
                }
                throw new Error("Trip changed or equipment is unavailable. Refresh the plan.");
            }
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
    async function changeRollout(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();
        const c = scope.current;
        if (!c || c.signal.aborted || busy || rolloutWrite.current || !rollout || rolloutUnavailable || !reviewNote.trim()) return;
        rolloutWrite.current=true;
        ++rolloutRead.current;
        setBusy(true);
        setMessage("");
        try {
            const response = await adminFetch(endpoint + "/rollout", authorization, {
                method: "PUT",
                signal: c.signal,
                headers: {"Content-Type": "application/json"},
                body: JSON.stringify({automated: !rollout.automated, reviewNote: reviewNote.trim(), expectedAutomated: rollout.automated}),
            });
            if (response.status===409) throw new Error("Another supervisor changed the branch mode. Review the refreshed mode before retrying.");
            if (!response.ok) throw new Error("Could not confirm the branch mode. Check the current mode before retrying.");
            const changed = await response.json() as Rollout;
            if (!c.signal.aborted) {
                applyRollout(changed);
                setReviewNote("");
                setMessage(changed.automated ? "Branch approval recorded." : "Shadow mode restored.");
            }
        } catch (error) {
            if (!c.signal.aborted) {
                setRolloutUnavailable(true);
                setMessage(error instanceof Error ? error.message : "Could not update dispatch mode.");
            }
        } finally {
            rolloutWrite.current=false;
            if (!c.signal.aborted) {
                setBusy(false);
                void refreshRollout(c.signal);
            }
        }
    }

    function confirmPickup(event:FormEvent<HTMLFormElement>,trip:Trip){
        event.preventDefault();
        const form=event.currentTarget;
        const data=new FormData(form);
        const code=String(data.get("code")??"");
        const orderNumbers=data.getAll("checkedOrder").map(String);
        if(!/^[0-9]{6}$/.test(code)||orderNumbers.length!==trip.stops.length)return;
        const field=form.querySelector<HTMLInputElement>("[name=code]");
        if(field)field.value="";
        void action("dispatch",trip.id,{code,orderNumbers});
    }
    async function rescue(e:FormEvent<HTMLFormElement>,trip:Trip){
        e.preventDefault();const c=scope.current;if(!c||c.signal.aborted||busy)return;
        const data=new FormData(e.currentTarget);
        const arrivalMinutes=trip.stops.filter(s=>s.state==="OUT_FOR_DELIVERY").map(s=>Number(data.get("eta-"+s.orderId)));
        setBusy(true);setMessage("");
        try{
            const result=await adminFetch(endpoint+"/"+trip.id+"/rescue",authorization,{method:"POST",headers:{"Content-Type":"application/json"},signal:c.signal,body:JSON.stringify({replacementRiderId:Number(data.get("rider")),handoverConfirmed:data.get("handover")==="on",reason:String(data.get("reason")),originalCompensation:Number(data.get("original")),replacementCompensation:Number(data.get("replacement")),arrivalMinutes})});
            if(!result.ok)throw new Error("Rescue was not confirmed. Check rider availability, permissions and remaining stops.");
            if(!c.signal.aborted){setRescueTrip(null);setMessage("Package custody transferred. Replacement rider can confirm remaining deliveries.");}
        }catch(error){if(!c.signal.aborted)setMessage(error instanceof Error?error.message:"Could not confirm rescue.");}
        finally{if(!c.signal.aborted)setBusy(false);}
    }
    if(trips===null)return null;
    const filter=tripSearch.trim().toLowerCase();
    const matching=trips.filter(trip=>trip.rider.toLowerCase().includes(filter)
        ||trip.stops.some(stop=>stop.orderNumber.toLowerCase().includes(filter)));
    const pageSize=12;
    const page=Math.min(tripPage,Math.max(0,Math.ceil(matching.length/pageSize)-1));
    return <section className="space-y-4 rounded-2xl border border-[#e8ded6] bg-[#fffaf5] p-4 sm:p-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
            <div><h2 className="text-xl font-bold text-[#7a1625]">Delivery trips</h2><p className="text-sm text-stone-700">Group nearby orders by readiness, road distance and rider availability.</p></div>
            <button disabled={busy} onClick={()=>void action("preview")} className="min-h-12 rounded-xl bg-[#7a1625] px-4 font-semibold text-white disabled:opacity-50">Optimize trips</button>
        </div>
        {rollout && <div className="space-y-3 rounded-xl border bg-white p-4">
            <h3 className="font-semibold">{rollout.automated && rollout.schedulerEnabled
                ? "Automatic offers active" : "Shadow mode"}</h3>
            <p className="text-sm text-stone-700">{rollout.automated && !rollout.schedulerEnabled
                ? "This branch is approved. The scheduler switch is off."
                : "Compare the recommendations with the trips and manual assignments on this board."}</p>
            {rolloutUnavailable && <p role="status">Current branch mode could not be verified. Reconnect to refresh.</p>}
            {canRescue && <form className="flex flex-wrap items-end gap-2" onSubmit={changeRollout}>
                <label className="grow text-sm font-medium">{rollout.automated
                    ? "Reason for returning to shadow" : "Device and route review evidence"}
                    <input required maxLength={240} value={reviewNote} onChange={event => setReviewNote(event.target.value)}
                        className="mt-1 block min-h-11 w-full rounded-lg border px-3" />
                </label>
                <button type="submit" disabled={busy || rolloutUnavailable || !reviewNote.trim()}
                    className="min-h-11 rounded-lg border border-[#7a1625] px-3 font-semibold text-[#7a1625] disabled:opacity-50">
                    {rollout.automated ? "Return to shadow" : "Approve automatic offers"}
                </button>
            </form>}
        </div>}
        {message&&<p role="status" className="rounded-lg bg-white p-3 text-sm">{message}</p>}
        <label className="block text-sm font-semibold">Find a rider or order
            <input type="search" value={tripSearch} onChange={event=>{setTripSearch(event.target.value);setTripPage(0);}}
                className="mt-1 block min-h-11 w-full max-w-md rounded-lg border bg-white px-3" />
        </label>
        {filter&&matching.length===0&&<p role="status" className="text-sm">No matching trips.</p>}
        {proposal&&<div className="rounded-xl border border-[#e8ded6] bg-white p-4">
            <div className="flex items-center justify-between gap-2"><h3 className="font-bold">Proposed trips</h3><span className="text-sm text-stone-700">{proposal.canOffer && !proposal.plan.trips.length && !proposal.roadBased ? "No trips ready" : proposal.roadBased ? "Road routes" : "Estimated routes"}</span></div>
            <p className="mt-1 text-sm">{proposal.plan.candidates} feasible routes evaluated</p>
            {proposal.plan.trips.map(trip=><div key={trip.riderId} className="mt-3 border-t pt-3">
                <div className="flex flex-wrap justify-between gap-2"><strong>{trip.stops.length} {trip.stops.length===1?"order":"orders"} · Rider #{trip.riderId}</strong><span>{(trip.metres/1000).toFixed(1)} km · {money(trip.payout)} est. payout</span></div>
                <p className="text-sm text-stone-700">Pickup {ist(trip.departure)} · Return {ist(trip.returnAt)} IST</p>
                <ol className="mt-2 list-decimal pl-5 text-sm">{trip.stops.map(stop=><li key={stop.orderId}>Order #{stop.orderId} · {ist(stop.eta)}</li>)}</ol>
            </div>)}
            {proposal.plan.unserved.length>0&&<p className="mt-3 text-sm font-medium text-[#7a1625]">{proposal.plan.unserved.length} orders need another rider or a later plan.</p>}
            {proposal.attention?.length>0&&<p role="alert" className="mt-3 text-sm font-medium text-[#7a1625]">Orders need attention (overdue, holding limit, missing pin, or currently infeasible): {proposal.attention.map(id=>"#"+id).join(", ")}. Use the dispatch desk to resolve safely.</p>}
            {proposal.deferred.length>0&&<p className="text-sm">{proposal.deferred.length} orders have a short batching wait.</p>}
            {proposal.revisionPossible&&<p className="mt-2 text-sm">Accepted uncollected trips may be expanded if a safe revised offer is available; the rider must accept again.</p>}
            {!proposal.canOffer&&<p role="status" className="mt-3 text-sm">Live road routing is unavailable. Review the manual dispatch options before assigning a rider.</p>}
            {canDispatch&&<button disabled={busy||!proposal.canOffer||(!proposal.plan.trips.length&&!proposal.revisionPossible)} onClick={()=>void action("offer")} className="mt-4 min-h-12 w-full rounded-xl bg-[#7a1625] font-semibold text-white disabled:opacity-50">Offer optimized trips</button>}
        </div>}
        {!trips.length&&<p className="rounded-xl border border-dashed p-5 text-center text-sm text-stone-700">No live trip offers or grouped deliveries.</p>}
        <div className="grid gap-3 lg:grid-cols-2">{matching.slice(page*pageSize,(page+1)*pageSize).map(trip=><article key={trip.id} className="rounded-xl border border-[#e8ded6] bg-white p-4 shadow-sm">
            <div className="flex items-start justify-between gap-2"><div><h3 className="font-bold">{trip.rider} · {trip.stops.length} stops</h3><p className="text-sm text-stone-700">{(trip.metres/1000).toFixed(1)} km · {money(trip.payout)} est. payout</p></div><span className="rounded-full bg-[#f7ecdc] px-3 py-1 text-sm font-semibold capitalize text-[#7a1625]">{label(trip.state)}</span></div>
            <p className="mt-3 text-sm">Pickup {ist(trip.departure)} · {trip.state === "IN_PROGRESS" ? (trip.liveRoadForecast ? `Expected branch return ${ist(trip.returnAt)} IST` : "Live return estimate unavailable") : `Planned return ${ist(trip.returnAt)} IST`}</p>
            {trip.revisionOf&&<p className="text-sm font-semibold">Revised trip · original remains assigned until rider accepts</p>}
            {trip.state==="OFFERED"&&<p className="text-sm">Response by {ist(trip.expiresAt)}</p>}
            <ol className="my-3 space-y-2">{trip.stops.map(stop=><li key={stop.orderId} className="flex gap-3 rounded-lg bg-stone-50 p-3">
                <span className="grid h-8 w-8 shrink-0 place-items-center rounded-full bg-[#7a1625] font-bold text-white">{stop.sequence}</span>
                <div className="min-w-0"><p className="font-semibold">{stop.orderNumber}</p><p className="break-words text-sm text-stone-700">{stop.address}</p>{stop.preferredArrival && <p className="text-sm">Preferred arrival: {stop.preferredArrival.slice(0, 5)} IST (not guaranteed)</p>}<p className="text-sm capitalize">{label(stop.state)}{(trip.state !== "IN_PROGRESS" || trip.liveRoadForecast) && <> · ETA {ist(stop.eta)}</>}</p></div>
            </li>)}</ol>
            {canDispatch&&["OFFERED","ACCEPTED"].includes(trip.state)&&<button disabled={busy} onClick={()=>void action("cancel",trip.id)} className="mb-2 min-h-11 w-full rounded-xl border border-[#7a1625] font-semibold text-[#7a1625]">Release trip</button>}
            {canRescue&&trip.state==="IN_PROGRESS"&&<><button disabled={busy} onClick={()=>setRescueTrip(rescueTrip===trip.id?null:trip.id)} className="mb-2 min-h-11 w-full rounded-xl border border-[#7a1625] font-semibold text-[#7a1625]">Supervisor rescue / handover</button>
            {rescueTrip===trip.id&&<form onSubmit={e=>void rescue(e,trip)} className="space-y-3 rounded-xl border border-stone-200 p-3 text-sm">
                <p className="font-semibold">Transfer undelivered packages only after actual handover.</p>
                <label className="block">Replacement rider ID<input required name="rider" type="number" min="1" className="mt-1 w-full rounded-lg border p-2"/></label>
                <label className="block">Incident reason<input required name="reason" maxLength={240} className="mt-1 w-full rounded-lg border p-2"/></label>
                {trip.stops.filter(s=>s.state==="OUT_FOR_DELIVERY").map(s=><label key={s.orderId} className="block">Order {s.orderNumber} · arrival in minutes<input required name={"eta-"+s.orderId} type="number" min="1" max="180" className="mt-1 w-full rounded-lg border p-2"/></label>)}
                <label className="block">Original rider compensation (₹)<input required name="original" type="number" min="0" step=".01" className="mt-1 w-full rounded-lg border p-2"/></label>
                <label className="block">Replacement rider compensation (₹)<input required name="replacement" type="number" min="0" step=".01" className="mt-1 w-full rounded-lg border p-2"/></label>
                <label className="flex items-start gap-2"><input required name="handover" type="checkbox"/>I verified physical handover of all remaining packages and agreed compensation with both riders.</label>
                <button disabled={busy} type="submit" className="min-h-11 w-full rounded-xl bg-[#7a1625] text-white font-semibold">Confirm rescue transfer</button>
            </form>}</>}
            {canDispatch&&trip.state==="ACCEPTED"&&(trip.stops.some(stop=>stop.state!=="READY_FOR_DELIVERY")
                ? <p className="rounded-lg bg-stone-100 p-3 text-sm">Pickup opens when every order on this trip is ready.</p>
                : <form onSubmit={event=>confirmPickup(event,trip)} className="space-y-3 rounded-xl border border-stone-200 p-3">
                    <h4 className="font-semibold">Hand over to {trip.rider}</h4>
                    <p className="text-sm text-stone-700">Match each package label, then enter the pickup code shown on the rider’s phone.</p>
                    <div key={trip.stops.map(stop=>stop.orderNumber).join(",")} className="space-y-2">
                        {trip.stops.map(stop=><label key={stop.orderId} className="flex min-h-11 items-center gap-3 rounded-lg border px-3">
                            <input required name="checkedOrder" type="checkbox" value={stop.orderNumber} />
                            Order {stop.orderNumber}
                        </label>)}
                    </div>
                    <label className="block text-sm font-semibold">Rider pickup code
                        <input required name="code" inputMode="numeric" type="password" autoComplete="off"
                            pattern="[0-9]{6}" maxLength={6} className="mt-1 block min-h-11 w-full rounded-lg border px-3" />
                    </label>
                    <button disabled={busy} type="submit" className="min-h-12 w-full rounded-xl bg-[#7a1625] font-semibold text-white disabled:opacity-50">
                        Confirm branch pickup
                    </button>
                </form>)}
        </article>)}</div>
        {matching.length>pageSize&&<nav aria-label="Trip pages" className="flex flex-wrap items-center gap-3">
            <button type="button" disabled={page===0} onClick={()=>setTripPage(page-1)} className="min-h-11 rounded-lg border px-4 disabled:opacity-50">Previous</button>
            <span className="text-sm">{page*pageSize+1}–{Math.min((page+1)*pageSize,matching.length)} of {matching.length}</span>
            <button type="button" disabled={(page+1)*pageSize>=matching.length} onClick={()=>setTripPage(page+1)} className="min-h-11 rounded-lg border px-4 disabled:opacity-50">Next</button>
        </nav>}
    </section>;
}
