"use client";
import DeliveryOperationsPanel from "@/components/admin/DeliveryOperationsPanel";
import DeliveryEconomicsPanel from "@/components/admin/DeliveryEconomicsPanel";
import RiderPayoutPanel from "@/components/admin/RiderPayoutPanel";
import DeliveryTripBoard from "@/components/admin/DeliveryTripBoard";
import {T} from "@/lib/language";


import {useCallback, useEffect, useRef, useState} from "react";
import Link from "next/link";
import {useAdminAuth} from "@/contexts/AdminAuthContext";
import {useAdminBranchOptions} from "@/hooks/useAdminBranchOptions";
import {adminFetch} from "@/services/adminApi";
import {preferredAdminBranchId, rememberAdminBranchId} from "@/lib/adminBranchSelection";

type Row = {orderId: number; orderNumber: string; windowId: number; date: string;
    start: string; end: string; orderStatus: string; riderId: number | null; state: string | null;
    customerPhone: string; address: string; tripId?: string | null; returnedNeedsPreparation?: boolean; preferredArrival?: string | null};
type Rider = {id: number; displayName: string; active: boolean};

export default function DeliveryDispatchPage() {
    const {profile, authorization, hasPermission} = useAdminAuth();
    const {branches, error: branchError, retry: retryBranches} = useAdminBranchOptions(profile, authorization);
    const [branchId, setBranchId] = useState<number | null>(null);
    const activeBranch = profile ? preferredAdminBranchId(profile.staffId, branches, branchId) : null;
    if (!hasPermission("ORDER_VIEW")) return <p>Delivery dispatch access is unavailable.</p>;
    return <main className="mx-auto max-w-6xl space-y-4 px-4 py-5 sm:px-6">
        <header className="grid gap-2">
            <h1 className="text-2xl font-bold"><T text="Delivery dispatch"/></h1>
            <p className="text-sm text-stone-700">Manage today’s deliveries, rider handoffs and exceptions. Times are IST.</p>
        </header>
        <div className="grid gap-3 rounded-xl border border-stone-300 bg-white p-3 sm:grid-cols-[minmax(0,1fr)_auto] sm:items-end">
            <label className="block min-w-0 text-sm font-semibold"><span id="dispatch-branch-label"><T text="Branch"/></span>
                <select aria-labelledby="dispatch-branch-label" className="mt-1 block min-h-11 w-full min-w-0 rounded-lg border border-stone-500 bg-white px-3 text-stone-900" value={activeBranch ?? ""}
                    onChange={event => {const next = Number(event.target.value); setBranchId(next); if (profile) rememberAdminBranchId(profile.staffId, next);}}>
                    {!activeBranch && <option value="">Select a branch</option>}
                    {branches.map(branch => <option key={branch.id} value={branch.id}>{branch.name}</option>)}
                </select>
            </label>
            {activeBranch && <Link href="/admin/delivery-dispatch/setup" className="inline-flex min-h-11 items-center justify-center rounded-lg border border-stone-500 px-4 text-sm font-semibold">Set up riders and delivery zones</Link>}
        </div>
        {branchError && <p role="alert">{branchError} <button type="button" className="min-h-11 underline" onClick={retryBranches}>Retry</button></p>}
        {activeBranch && authorization ? <DispatchWorkspace key={`${profile?.staffId}:${activeBranch}`} activeBranch={activeBranch} authorization={authorization}/>
            : !branchError && <p role="status">Select an accessible branch to view deliveries.</p>}
    </main>;
}

function DispatchWorkspace({activeBranch, authorization}: {activeBranch: number; authorization: string}) {
    const {profile, hasPermission} = useAdminAuth();
    const path = `/api/admin/branches/${activeBranch}/delivery-dispatch`;
    const [rows, setRows] = useState<Row[]>([]);
    const [riders, setRiders] = useState<Rider[]>([]);
    const [chosen, setChosen] = useState<Record<number, string>>({});
    const [message, setMessage] = useState("");
    const [busy, setBusy] = useState(false);
    const [orderSearch, setOrderSearch] = useState("");
    const [deliveryStage, setDeliveryStage] = useState("");
    const [orderPage, setOrderPage] = useState(0);
    const [loaded, setLoaded] = useState(false);
    const [refreshing, setRefreshing] = useState(false);
    const revision = useRef(0);
    const scope = useRef<AbortController | null>(null);
    const refresh = useCallback(async (signal?: AbortSignal) => {
        const lifecycle = scope.current;
        if (!lifecycle || lifecycle.signal.aborted) return;
        const request = ++revision.current;
        const combined = signal ? AbortSignal.any([signal, lifecycle.signal]) : lifecycle.signal;
        setRefreshing(true);
        try {
            const [ordersResponse, ridersResponse] = await Promise.all([
                adminFetch(path, authorization, {signal: combined}), adminFetch(`${path}/riders`, authorization, {signal: combined})]);
            if (!ordersResponse.ok || !ridersResponse.ok) throw new Error("Dispatch board is unavailable. Check pilot access and retry.");
            const [orders, roster] = await Promise.all([ordersResponse.json() as Promise<Row[]>, ridersResponse.json() as Promise<Rider[]>]);
            if (combined.aborted || revision.current !== request) return;
            setRows(orders); setRiders(roster); setLoaded(true);
        } finally {
            if (!lifecycle.signal.aborted && revision.current === request) setRefreshing(false);
        }
    }, [authorization, path]);
    useEffect(() => {
        const controller = new AbortController();
        scope.current = controller;
        void Promise.resolve().then(() => refresh(controller.signal)).catch(error => {if (!controller.signal.aborted) setMessage(String(error));});
        return () => {controller.abort(); scope.current = null;};
    }, [refresh]);
    async function send(url: string, body: object) {
        if (!authorization || busy || scope.current?.signal.aborted) return;
        setBusy(true); setMessage("");
        try {
            const result = await adminFetch(url, authorization, {method: "POST",
                headers: {"Content-Type": "application/json"}, body: JSON.stringify(body)});
            if (!result.ok) throw new Error("Action failed. Refresh the order, rider and window before trying again.");
            await refresh(); setMessage("Dispatch record updated.");
        } catch (error) {setMessage(error instanceof Error ? error.message : "Dispatch update failed.");}
        finally {setBusy(false);}
    }
    const term = orderSearch.trim().toLowerCase();
    const matchingOrders = rows.filter(row => row.orderNumber.toLowerCase().includes(term)
        && (!deliveryStage || row.orderStatus === deliveryStage));
    const pageSize = 15;
    const shownPage = Math.min(orderPage, Math.max(0, Math.ceil(matchingOrders.length / pageSize) - 1));
    return <div className="space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="min-w-0"><h2 className="font-bold">Live operations</h2><p role="status" className="text-sm text-stone-700">{refreshing ? "Refreshing delivery board…" : loaded ? "Delivery board updated" : "Delivery board not yet loaded"}</p></div>
            <button type="button" disabled={refreshing} className="min-h-11 rounded-lg border border-stone-500 bg-white px-4 font-semibold disabled:bg-stone-200" onClick={() => refresh().catch(error => setMessage(String(error)))}><T text="Refresh"/></button>
        </div>
        {message && <p role="status" className="rounded-lg bg-stone-100 p-3 text-sm text-stone-900">{message}</p>}
        {loaded && <div className="grid grid-cols-2 gap-2 sm:grid-cols-3" aria-label="Delivery overview">
            {[[ "Ready at branch", rows.filter(row=>row.orderStatus==="READY_FOR_DELIVERY").length],["With rider",rows.filter(row=>row.orderStatus==="OUT_FOR_DELIVERY").length],["Exceptions",rows.filter(row=>row.state==="EXCEPTION").length]].map(([label,count])=><div key={label} className="rounded-xl border border-stone-300 bg-white p-3"><p className="text-sm text-stone-700">{label}</p><strong className="text-2xl tabular-nums">{count}</strong></div>)}
        </div>}
        {path && authorization && <DeliveryOperationsPanel key={`operations:${profile?.staffId}:${path}`} path={path} authorization={authorization} rows={rows} canPause={hasPermission("BRANCH_MANAGE")} canDispatch={hasPermission("ORDER_DISPATCH_DELIVERY")} canPrepare={hasPermission("ORDER_START_PREPARATION")} canComplete={hasPermission("BRANCH_MANAGE") && hasPermission("ORDER_CONFIRM_DELIVERY")} refreshBoard={refresh} />}
        {path && authorization && <DeliveryTripBoard key={`trips:${profile?.staffId}:${path}`} path={path} authorization={authorization} canDispatch={hasPermission("ORDER_DISPATCH_DELIVERY")} canRescue={hasPermission("ORDER_DISPATCH_DELIVERY")&&hasPermission("BRANCH_MANAGE")} />}
        <section className="space-y-3" aria-label="Delivery orders">
            <h2 className="text-xl font-bold">Delivery orders</h2>
            <div className="grid min-w-0 gap-3 sm:grid-cols-2">
                <label className="block min-w-0 text-sm font-semibold">Find order number
                    <input type="search" value={orderSearch} onChange={event=>{setOrderSearch(event.target.value);setOrderPage(0);}}
                        className="mt-1 block min-h-11 w-full min-w-0 rounded-lg border border-stone-500 bg-white px-3 text-stone-900" />
                </label>
                <label className="block text-sm font-semibold">Status
                    <select className="mt-1 block min-h-11 w-full min-w-0 rounded-lg border border-stone-500 bg-white px-3 text-stone-900" value={deliveryStage}
                        onChange={event=>{setDeliveryStage(event.target.value);setOrderPage(0);}}>
                        <option value="">All orders</option><option value="READY_FOR_DELIVERY">Ready at branch</option>
                        <option value="OUT_FOR_DELIVERY">With rider</option><option value="DELIVERED">Delivered</option>
                    </select>
                </label>
            </div>
        </section>
        {loaded && !matchingOrders.length && <p role="status">{rows.length ? "No orders match your search." : "No active deliveries for this branch."}</p>}
        <div className="grid gap-4">{matchingOrders.slice(shownPage*pageSize,(shownPage+1)*pageSize).map(row => <section key={row.orderId} className="rounded-xl border bg-white p-4">
            <div className="flex flex-wrap justify-between gap-2"><strong>{row.orderNumber}</strong>
                <span>{row.date} · {row.start.slice(0, 5)}–{row.end.slice(0, 5)} IST</span></div>
            <p className="mt-2 text-sm font-semibold">{row.orderStatus.replaceAll("_", " ")} · {riders.find(r=>r.id===row.riderId)?.displayName ?? (row.riderId ? `Rider #${row.riderId}` : "Unassigned")}</p><p className="mt-1 break-words text-sm">{row.address}</p>{row.preferredArrival && <p className="mt-1 text-sm">Preferred arrival: {row.preferredArrival.slice(0, 5)} IST (not guaranteed)</p>}
            <p>Customer contact: <a href={`tel:${row.customerPhone}`}>{row.customerPhone}</a></p>
            <div className="mt-3 flex flex-wrap gap-2">
                {row.orderStatus === "READY_FOR_DELIVERY" && hasPermission("BRANCH_MANAGE") &&
                    <button type="button" disabled={busy || !chosen[row.orderId]} className="inline-flex min-h-11 items-center rounded-lg border border-stone-400 px-3 py-2 text-sm font-semibold"
                        onClick={async () => {
                            if (!authorization) return;
                            setBusy(true); setMessage("");
                            try {
                                const result = await adminFetch(`${path}/riders/${chosen[row.orderId]}/windows/${row.windowId}`,
                                    authorization, {method: "PUT", headers: {"Content-Type": "application/json"},
                                        body: JSON.stringify({available: true})});
                                if (!result.ok) throw new Error("Could not register rider availability.");
                                setMessage("Rider availability registered for this window.");
                            } catch (error) {setMessage(String(error));} finally {setBusy(false);}
                        }}>Mark rider available</button>}
                {row.orderStatus === "READY_FOR_DELIVERY" && hasPermission("ORDER_DISPATCH_DELIVERY") && <>
                    <select aria-label={`Rider for ${row.orderNumber}`} className="min-h-11 max-w-full rounded-lg border p-2" value={chosen[row.orderId] ?? ""}
                        onChange={event => setChosen(current => ({...current, [row.orderId]: event.target.value}))}>
                        <option value="">Choose available rider</option>{riders.filter(r => r.active).map(r =>
                        <option key={r.id} value={r.id}>{r.displayName} (#{r.id})</option>)}</select>
                    <button type="button" disabled={busy || !chosen[row.orderId] || (!!row.riderId && row.state !== "EXCEPTION")} className="min-h-11 rounded-lg bg-[#7a1625] px-4 py-2 font-semibold text-white disabled:bg-stone-200 disabled:text-stone-700"
                        onClick={() => send(`${path}/orders/${row.orderId}/assign`, {riderId: Number(chosen[row.orderId])})}>Assign</button>
                </>}
                {hasPermission("ORDER_DISPATCH_DELIVERY") && <button type="button" disabled={busy} className="inline-flex min-h-11 items-center rounded-lg border border-stone-400 px-3 py-2 text-sm font-semibold"
                    onClick={() => {const detail = window.prompt("Describe the delay or handoff issue");
                        if (detail?.trim()) void send(`${path}/orders/${row.orderId}/exception`,
                            {reason: "OTHER", detail: detail.trim(), customerContacted: false});}}>Record exception</button>}
                {row.orderStatus === "READY_FOR_DELIVERY" && row.state === "ASSIGNED" && row.riderId && !row.tripId
                    && hasPermission("ORDER_DISPATCH_DELIVERY") && <button type="button" disabled={busy}
                        className="inline-flex min-h-11 items-center rounded-lg border border-stone-400 px-3 py-2 text-sm font-semibold" onClick={() => {
                            const detail = window.prompt("Confirm this rider did not collect the order. Why are you releasing the assignment?");
                            if (detail?.trim()) void send(`${path}/orders/${row.orderId}/exception`,
                                {reason: "RIDER_NO_SHOW", detail: detail.trim(), customerContacted: false, expectedRider: row.riderId});
                        }}>Rider did not collect</button>}
                {row.orderStatus === "DELIVERED" && hasPermission("ORDER_CONFIRM_DELIVERY") && <button type="button" disabled={busy}
                    onClick={() => {const cost = window.prompt("Actual journey cost (INR)");
                        if (cost !== null && cost.trim() !== "" && Number.isFinite(Number(cost)) && Number(cost) >= 0)
                            void send(`${path}/orders/${row.orderId}/outcome`, {actualJourneyCost: Number(cost), outcome: "DELIVERED"});}}
                    className="inline-flex min-h-11 items-center rounded-lg border border-stone-400 px-3 py-2 text-sm font-semibold">Record journey cost</button>}
                <Link className="inline-flex min-h-11 items-center rounded-lg border border-stone-400 px-3 py-2 text-sm font-semibold" href="/admin/orders">Open orders</Link>
            </div>
        </section>)}</div>
        {matchingOrders.length>pageSize&&<nav className="flex flex-wrap items-center gap-3" aria-label="Delivery order pages">
            <button type="button" disabled={shownPage===0} onClick={()=>setOrderPage(shownPage-1)} className="min-h-11 rounded-lg border px-4 disabled:opacity-50">Previous</button>
            <span className="text-sm">{shownPage*pageSize+1}–{Math.min((shownPage+1)*pageSize,matchingOrders.length)} of {matchingOrders.length}</span>
            <button type="button" disabled={(shownPage+1)*pageSize>=matchingOrders.length} onClick={()=>setOrderPage(shownPage+1)} className="min-h-11 rounded-lg border px-4 disabled:opacity-50">Next</button>
        </nav>}
        {activeBranch && authorization && (hasPermission("PAYROLL_MANAGE") || hasPermission("REPORT_VIEW")) &&
            <details className="rounded-xl border border-stone-300 bg-white p-4">
                <summary className="min-h-11 cursor-pointer font-semibold">Earnings and rider payouts</summary>
        {activeBranch && authorization && hasPermission("PAYROLL_MANAGE") && <RiderPayoutPanel
            key={`payouts:${profile?.staffId}:${activeBranch}`} branchId={activeBranch} authorization={authorization} canReconcile={hasPermission("BRANCH_MANAGE")} />}
        {activeBranch && authorization && hasPermission("REPORT_VIEW") && <DeliveryEconomicsPanel
            key={`economics:${profile?.staffId}:${activeBranch}`} branchId={activeBranch} authorization={authorization} />}
            </details>}
    </div>;
}
