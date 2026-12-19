"use client";
import DeliveryOperationsPanel from "@/components/admin/DeliveryOperationsPanel";
import DeliveryEconomicsPanel from "@/components/admin/DeliveryEconomicsPanel";
import RiderPayoutPanel from "@/components/admin/RiderPayoutPanel";
import DeliveryTripBoard from "@/components/admin/DeliveryTripBoard";
import RiderDeviceRoster from "@/components/admin/RiderDeviceRoster";
import {DeliveryZonesSettings} from "@/components/admin/DeliveryZonesSettings";
import {T} from "@/lib/language";


import {useCallback, useEffect, useState} from "react";
import Link from "next/link";
import {useAdminAuth} from "@/contexts/AdminAuthContext";
import {useAdminBranchOptions} from "@/hooks/useAdminBranchOptions";
import {adminFetch} from "@/services/adminApi";
import {preferredAdminBranchId, rememberAdminBranchId} from "@/lib/adminBranchSelection";

type Row = {orderId: number; orderNumber: string; windowId: number; date: string;
    start: string; end: string; orderStatus: string; riderId: number | null; state: string | null;
    customerPhone: string; address: string; tripId?: string | null; returnedNeedsPreparation?: boolean};
type Rider = {id: number; displayName: string; active: boolean};

export default function DeliveryDispatchPage() {
    const {profile, authorization, hasPermission} = useAdminAuth();
    const {branches, error: branchError, retry: retryBranches} = useAdminBranchOptions(profile, authorization);
    const [branchId, setBranchId] = useState<number | null>(null);
    const [rows, setRows] = useState<Row[]>([]);
    const [riders, setRiders] = useState<Rider[]>([]);
    const [chosen, setChosen] = useState<Record<number, string>>({});
    const [message, setMessage] = useState("");
    const [busy, setBusy] = useState(false);
    const [orderSearch, setOrderSearch] = useState("");
    const [deliveryStage, setDeliveryStage] = useState("");
    const [orderPage, setOrderPage] = useState(0);
    const activeBranch = profile ? preferredAdminBranchId(profile.staffId, branches, branchId) : null;
    const path = activeBranch ? `/api/admin/branches/${activeBranch}/delivery-dispatch` : "";
    const refresh = useCallback(async (signal?: AbortSignal) => {
        if (!authorization || !path) return;
        const [ordersResponse, ridersResponse] = await Promise.all([
            adminFetch(path, authorization, {signal}), adminFetch(`${path}/riders`, authorization, {signal})]);
        if (!ordersResponse.ok || !ridersResponse.ok) throw new Error("Dispatch board is unavailable. Check pilot access and retry.");
        if (signal?.aborted) return;
        setRows(await ordersResponse.json() as Row[]);
        setRiders(await ridersResponse.json() as Rider[]);
    }, [authorization, path]);
    useEffect(() => {
        const controller = new AbortController();
        void Promise.resolve().then(() => refresh(controller.signal))
            .catch(error => {if (!controller.signal.aborted) setMessage(String(error));});
        return () => controller.abort();
    }, [refresh]);
    async function send(url: string, body: object) {
        if (!authorization) return;
        setBusy(true); setMessage("");
        try {
            const result = await adminFetch(url, authorization, {method: "POST",
                headers: {"Content-Type": "application/json"}, body: JSON.stringify(body)});
            if (!result.ok) throw new Error("Action failed. Refresh the order, rider and window before trying again.");
            await refresh(); setMessage("Dispatch record updated.");
        } catch (error) {setMessage(error instanceof Error ? error.message : "Dispatch update failed.");}
        finally {setBusy(false);}
    }
    if (!hasPermission("ORDER_VIEW")) return <p>Delivery dispatch access is unavailable.</p>;
    const term = orderSearch.trim().toLowerCase();
    const matchingOrders = rows.filter(row => row.orderNumber.toLowerCase().includes(term)
        && (!deliveryStage || row.orderStatus === deliveryStage));
    const pageSize = 15;
    const shownPage = Math.min(orderPage, Math.max(0, Math.ceil(matchingOrders.length / pageSize) - 1));
    return <main className="mx-auto max-w-6xl space-y-5 p-5">
        <h1 className="text-2xl font-bold"><T text="Delivery dispatch" /></h1>
        <p className="text-sm">Pilot rider assignments are limited to one order per rider and window. Window times are IST.</p>
        <label className="block"><T text="Branch" />{" "}<select className="ml-2 rounded border p-2" value={activeBranch ?? ""}
            onChange={event => {const next = Number(event.target.value); setRows([]); setRiders([]); setChosen({}); setOrderPage(0); setOrderSearch(""); setDeliveryStage(""); setBranchId(next); if (profile) rememberAdminBranchId(profile.staffId, next);}}>
            {branches.map(branch => <option key={branch.id} value={branch.id}>{branch.name}</option>)}
        </select></label>
        {branchError && <p role="alert">{branchError} <button type="button" className="underline" onClick={retryBranches}>Retry</button></p>}
        <button type="button" className="rounded border px-3 py-2" onClick={() => refresh().catch(error => setMessage(String(error)))}><T text="Refresh" /></button>
        {message && <p role="status">{message}</p>}
        {activeBranch && authorization && <>
            {hasPermission("BRANCH_MANAGE") && <section id="delivery-setup" className="scroll-mt-6 rounded-2xl border border-stone-200 bg-stone-50 p-4 sm:p-5">
                <h2 className="text-xl font-bold">Branch delivery setup</h2>
                <p className="mt-1 text-sm text-stone-700">Set delivery coverage and open a window before assigning riders.</p>
                <DeliveryZonesSettings key={`zones:${profile?.staffId}:${activeBranch}`} branchId={activeBranch} authorization={authorization} />
            </section>}
            <RiderDeviceRoster key={`riders:${profile?.staffId}:${activeBranch}`} path={path} branchId={activeBranch}
                authorization={authorization} canManage={hasPermission("BRANCH_MANAGE")}
                onRiderAdded={() => {void refresh().catch(() => setMessage("Rider added. Refresh the dispatch board to update assignment choices."));}} />
        </>}
        {path && authorization && <DeliveryOperationsPanel key={`operations:${profile?.staffId}:${path}`} path={path} authorization={authorization} rows={rows} canPause={hasPermission("BRANCH_MANAGE")} canDispatch={hasPermission("ORDER_DISPATCH_DELIVERY")} canPrepare={hasPermission("ORDER_START_PREPARATION")} canComplete={hasPermission("BRANCH_MANAGE") && hasPermission("ORDER_CONFIRM_DELIVERY")} refreshBoard={refresh} />}
        {path && authorization && <DeliveryTripBoard key={`trips:${profile?.staffId}:${path}`} path={path} authorization={authorization} canDispatch={hasPermission("ORDER_DISPATCH_DELIVERY")} canRescue={hasPermission("ORDER_DISPATCH_DELIVERY")&&hasPermission("BRANCH_MANAGE")} />}
        {activeBranch && authorization && hasPermission("PAYROLL_MANAGE") && <RiderPayoutPanel
            key={`payouts:${profile?.staffId}:${activeBranch}`} branchId={activeBranch} authorization={authorization} canReconcile={hasPermission("BRANCH_MANAGE")} />}
        {activeBranch && authorization && hasPermission("REPORT_VIEW") && <DeliveryEconomicsPanel
            key={`economics:${profile?.staffId}:${activeBranch}`} branchId={activeBranch} authorization={authorization} />}
        <section className="space-y-3" aria-label="Delivery orders">
            <h2 className="text-xl font-bold">Delivery orders</h2>
            <div className="flex flex-wrap gap-3">
                <label className="block text-sm font-semibold">Find order number
                    <input type="search" value={orderSearch} onChange={event=>{setOrderSearch(event.target.value);setOrderPage(0);}}
                        className="mt-1 block min-h-11 rounded-lg border px-3" />
                </label>
                <label className="block text-sm font-semibold">Status
                    <select className="mt-1 block min-h-11 rounded-lg border px-3" value={deliveryStage}
                        onChange={event=>{setDeliveryStage(event.target.value);setOrderPage(0);}}>
                        <option value="">All orders</option><option value="READY_FOR_DELIVERY">Ready at branch</option>
                        <option value="OUT_FOR_DELIVERY">With rider</option><option value="DELIVERED">Delivered</option>
                    </select>
                </label>
            </div>
        </section>
        {!matchingOrders.length && <p role="status">{rows.length ? "No orders match your search." : "No active deliveries for this branch."}</p>}
        <div className="grid gap-4">{matchingOrders.slice(shownPage*pageSize,(shownPage+1)*pageSize).map(row => <section key={row.orderId} className="rounded-xl border bg-white p-4">
            <div className="flex flex-wrap justify-between gap-2"><strong>{row.orderNumber}</strong>
                <span>{row.date} · {row.start.slice(0, 5)}–{row.end.slice(0, 5)} IST</span></div>
            <p>{row.orderStatus} · Rider {row.riderId ?? "unassigned"} · {row.address}</p>
            <p>Customer contact: <a href={`tel:${row.customerPhone}`}>{row.customerPhone}</a></p>
            <div className="mt-3 flex flex-wrap gap-2">
                {row.orderStatus === "READY_FOR_DELIVERY" && hasPermission("BRANCH_MANAGE") &&
                    <button type="button" disabled={busy || !chosen[row.orderId]} className="rounded border px-3 py-2"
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
                    <select aria-label={`Rider for ${row.orderNumber}`} className="rounded border p-2" value={chosen[row.orderId] ?? ""}
                        onChange={event => setChosen(current => ({...current, [row.orderId]: event.target.value}))}>
                        <option value="">Choose available rider</option>{riders.filter(r => r.active).map(r =>
                        <option key={r.id} value={r.id}>{r.displayName} (#{r.id})</option>)}</select>
                    <button type="button" disabled={busy || !chosen[row.orderId] || (!!row.riderId && row.state !== "EXCEPTION")} className="rounded bg-[#7a1625] px-4 py-2 text-white"
                        onClick={() => send(`${path}/orders/${row.orderId}/assign`, {riderId: Number(chosen[row.orderId])})}>Assign</button>
                </>}
                {hasPermission("ORDER_DISPATCH_DELIVERY") && <button type="button" disabled={busy} className="rounded border px-3 py-2"
                    onClick={() => {const detail = window.prompt("Describe the delay or handoff issue");
                        if (detail?.trim()) void send(`${path}/orders/${row.orderId}/exception`,
                            {reason: "OTHER", detail: detail.trim(), customerContacted: false});}}>Record exception</button>}
                {row.orderStatus === "READY_FOR_DELIVERY" && row.state === "ASSIGNED" && row.riderId && !row.tripId
                    && hasPermission("ORDER_DISPATCH_DELIVERY") && <button type="button" disabled={busy}
                        className="rounded border px-3 py-2" onClick={() => {
                            const detail = window.prompt("Confirm this rider did not collect the order. Why are you releasing the assignment?");
                            if (detail?.trim()) void send(`${path}/orders/${row.orderId}/exception`,
                                {reason: "RIDER_NO_SHOW", detail: detail.trim(), customerContacted: false, expectedRider: row.riderId});
                        }}>Rider did not collect</button>}
                {row.orderStatus === "DELIVERED" && hasPermission("ORDER_CONFIRM_DELIVERY") && <button type="button" disabled={busy}
                    onClick={() => {const cost = window.prompt("Actual journey cost (INR)");
                        if (cost !== null && Number.isFinite(Number(cost)) && Number(cost) >= 0)
                            void send(`${path}/orders/${row.orderId}/outcome`, {actualJourneyCost: Number(cost), outcome: "DELIVERED"});}}
                    className="rounded border px-3 py-2">Record journey cost</button>}
                <Link className="rounded border px-3 py-2" href="/admin/orders">Open orders</Link>
            </div>
        </section>)}</div>
        {matchingOrders.length>pageSize&&<nav className="flex flex-wrap items-center gap-3" aria-label="Delivery order pages">
            <button type="button" disabled={shownPage===0} onClick={()=>setOrderPage(shownPage-1)} className="min-h-11 rounded-lg border px-4 disabled:opacity-50">Previous</button>
            <span className="text-sm">{shownPage*pageSize+1}–{Math.min((shownPage+1)*pageSize,matchingOrders.length)} of {matchingOrders.length}</span>
            <button type="button" disabled={(shownPage+1)*pageSize>=matchingOrders.length} onClick={()=>setOrderPage(shownPage+1)} className="min-h-11 rounded-lg border px-4 disabled:opacity-50">Next</button>
        </nav>}
    </main>;
}
