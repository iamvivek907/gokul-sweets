"use client";

import {useSearchParams} from "next/navigation";
import {Suspense, useCallback, useEffect, useRef, useState, type FormEvent} from "react";
import type {SupportCase, SupportDetails} from "@/components/customer/CustomerSupport";
import {useAdminAuth} from "@/contexts/AdminAuthContext";
import {useAdminBranchOptions} from "@/hooks/useAdminBranchOptions";
import {useStorefrontFeatures} from "@/hooks/useStorefrontFeatures";
import {formatBusinessTimestamp} from "@/lib/businessTime";
import {adminFetch} from "@/services/adminApi";
import {T} from "@/lib/language";

const path = "/api/admin/support";
const button = "min-h-11 rounded-lg border border-stone-400 bg-white px-3 py-2 font-semibold text-stone-900 disabled:opacity-50";
const field = "mt-1 block min-h-11 w-full rounded-lg border px-3";
const states: Record<string, string> = {NEW: "New", ASSIGNED: "Assigned", WAITING: "Waiting for customer",
    RESOLVED: "Resolved", REOPENED: "Reopened"};
const categories: Record<string, string> = {LATE: "Late or missing delivery", ITEMS: "Missing, wrong or damaged items",
    PAYMENT: "Payment or refund", GENERAL: "Something else"};
const actions: Record<string, string> = {OPENED: "Case opened", CUSTOMER_REPLY: "Customer reply",
    ASSIGN: "Assigned", REPLY: "Reply to customer", RESOLVE: "Resolve case", REOPEN: "Reopen case",
    REOPENED: "Reopening requested", NOTE: "Internal note", ROUTE: "Send to branch"};

export default function StaffSupportPage() {
    return <Suspense fallback={<p className="p-5" role="status"><T text="Loading support…" /></p>}>
        <StaffSupportContent />
    </Suspense>;
}

function StaffSupportContent() {
    const {profile, authorization, hasPermission} = useAdminAuth();
    const search = useSearchParams();
    const requestedCase = search.get("case") ?? "";
    const requestedBranch = search.get("branch") ?? "";
    const initialReference = /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(requestedCase)
        ? requestedCase : "";
    const initialBranch = /^[1-9][0-9]{0,18}$/.test(requestedBranch) ? requestedBranch : "";
    const features = useStorefrontFeatures();
    const enabled = features?.customerSupport && hasPermission("CUSTOMER_VIEW");
    const {branches, error, retry} = useAdminBranchOptions(enabled ? profile : null, authorization);
    if (!features) return <p className="p-5" role="status"><T text="Loading support…" /></p>;
    if (!features.customerSupport || !profile || !authorization || !hasPermission("CUSTOMER_VIEW"))
        return <p className="p-5"><T text="Support inbox is unavailable." /></p>;
    return <>
        {error && <p role="alert" className="px-4 pt-4">{error}{" "}
            <button type="button" className="underline" onClick={retry}>Retry</button></p>}
        <SupportInbox key={`${profile.staffId}:${initialReference}:${initialBranch}`}
            authorization={authorization} staffId={profile.staffId}
            branches={branches} owner={profile.roleName === "OWNER_ADMIN"}
            canTakeOver={hasPermission("BRANCH_MANAGE")} initialReference={initialReference}
            initialBranch={initialBranch} />
    </>;
}

function SupportInbox({authorization, staffId, branches, owner, canTakeOver, initialReference, initialBranch}: {
    authorization: string; staffId: number; branches: {id: number; name: string}[];
    owner: boolean; canTakeOver: boolean;
    initialReference: string; initialBranch: string;
}) {
    const [branchSelection, setBranch] = useState(initialBranch);
    const branch = branchSelection || (owner ? "" : String(branches[0]?.id ?? ""));
    const [state, setState] = useState("");
    const [backup, setBackup] = useState(false);
    const [offset, setOffset] = useState(0);
    const [reference, setReference] = useState(initialReference);
    const [message, setMessage] = useState("");
    const [routeTo, setRouteTo] = useState("");
    const [action, setAction] = useState("REPLY");
    const [detail, setDetail] = useState<SupportDetails>();
    const [queue, setQueue] = useState<{query: string; rows: SupportCase[]}>();
    const [busy, setBusy] = useState(false);
    const busyRef = useRef(false);
    const [error, setError] = useState("");
    const query = new URLSearchParams({offset: String(offset), backupOnly: String(backup)});
    if (branch) query.set("branchId", branch);
    if (state) query.set("state", state);
    const search = query.toString();
    const rows = queue?.query === search ? queue.rows : undefined;
    const selected = detail?.case.reference === reference ? detail.case : undefined;

    const load = useCallback(async (signal: AbortSignal) => {
        if (!owner && !branch) return;
        const result = await adminFetch(`${path}?${search}`, authorization, {signal});
        if (!result.ok) throw new Error("Could not load the support queue.");
        const cases = await result.json() as SupportCase[];
        if (!signal.aborted) setQueue({query: search, rows: cases});
    }, [authorization, branch, owner, search]);

    const open = useCallback(async (id: string, signal: AbortSignal) => {
        const result = await adminFetch(`${path}/${id}`, authorization, {signal});
        if (!result.ok) throw new Error("Could not load this case.");
        const snapshot = await result.json() as SupportDetails;
        if (!signal.aborted) setDetail(snapshot);
    }, [authorization]);

    useEffect(() => {
        const controller = new AbortController();
        const run = () => void load(controller.signal).catch(() => {
            if (!controller.signal.aborted) setError("Could not load the support queue.");
        });
        run();
        const timer = window.setInterval(() => {
            if (!document.hidden) run();
        }, 30000);
        return () => {controller.abort(); window.clearInterval(timer);};
    }, [load]);

    useEffect(() => {
        if (!reference) return;
        const controller = new AbortController();
        void Promise.resolve().then(() => open(reference, controller.signal)).catch(() => {
            if (!controller.signal.aborted) setError("Could not load this case.");
        });
        return () => controller.abort();
    }, [open, reference]);

    function resetQueue() {
        setOffset(0);
        setReference("");
        setDetail(undefined);
        setMessage("");
        setError("");
    }

    async function submit(event: FormEvent, nextAction: string) {
        event.preventDefault();
        if (!selected || busyRef.current) return;
        busyRef.current = true;
        setBusy(true);
        setError("");
        const signal = AbortSignal.timeout(12000);
        try {
            const result = await adminFetch(`${path}/${selected.reference}`, authorization, {
                method: "POST", signal, headers: {"Content-Type": "application/json"},
                body: JSON.stringify({version: selected.version, action: nextAction, message,
                    branchId: nextAction === "ROUTE" ? Number(routeTo) : null}),
            });
            if (result.status === 409) {
                const conflict = await result.json().catch(() => null) as {message?: string} | null;
                await open(selected.reference, AbortSignal.timeout(10000));
                throw new Error(conflict?.message ?? "The case changed. Review the latest history before retrying.");
            }
            if (!result.ok) throw new Error("The action could not be confirmed. Refresh before retrying.");
            setMessage("");
            if (nextAction === "ROUTE") { setReference(""); setDetail(undefined); }
            else await open(selected.reference, AbortSignal.timeout(10000));
            await load(AbortSignal.timeout(10000));
        } catch (failure) {
            setError(failure instanceof Error ? failure.message : "Could not confirm the support action.");
        } finally {
            busyRef.current = false;
            setBusy(false);
        }
    }

    const mine = (rows ?? []).filter(item => item.assignedStaffId === staffId && item.needsStaffSince).length;
    const oldest = rows?.filter(item => item.needsStaffSince)
        .reduce<string | null>((earliest, item) => !earliest || item.needsStaffSince! < earliest
            ? item.needsStaffSince! : earliest, null);
    const options = selected?.assignedStaffId === staffId
        ? selected.state === "RESOLVED" ? ["REOPEN", "NOTE"] : ["REPLY", "RESOLVE", "NOTE"]
        : ["NOTE"];
    const actionValue = options.includes(action) ? action : options[0];
    return <main className="mx-auto max-w-6xl space-y-5 p-4 sm:p-6">
        <h1 className="text-2xl font-bold"><T text="Support inbox" /></h1>
        <div className="flex flex-wrap items-end gap-3 rounded-xl border bg-white p-4">
            <label className="text-sm font-semibold"><T text="Branch" />
                <select className={field} value={branch} disabled={busy}
                    onChange={event => {setBranch(event.target.value); resetQueue();}}>
                    {owner && <option value="">General cases</option>}
                    {branches.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
                </select>
            </label>
            <label className="text-sm font-semibold"><T text="Status" />
                <select className={field} value={state} disabled={busy}
                    onChange={event => {setState(event.target.value); resetQueue();}}>
                    <option value="">All statuses</option>
                    {Object.entries(states).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
                </select>
            </label>
            <label className="inline-flex min-h-11 items-center gap-2 px-2">
                <input type="checkbox" checked={backup} disabled={busy}
                    onChange={event => {setBackup(event.target.checked); resetQueue();}} /> Backup queue
            </label>
            <button className={button} type="button" disabled={busy} onClick={() => {
                setError("");
                const signal = AbortSignal.timeout(10000);
                void Promise.all([load(signal), reference ? open(reference, signal) : Promise.resolve()])
                    .catch(() => setError("Support refresh failed. Try again."));
            }}><T text="Refresh" /></button>
        </div>
        {error && <p className="rounded-lg bg-amber-50 p-3" role="alert">{error}</p>}
        <div className="grid gap-4 lg:grid-cols-[minmax(18rem,1fr)_minmax(24rem,1.5fr)]">
            <section className="space-y-2" aria-label="Support cases">
                <p role="status" className="text-sm font-semibold">{rows ? `${mine} of your cases need a reply on this page` : "Loading cases…"}</p>
                {oldest && <p className="text-sm">Oldest waiting on this page: {formatBusinessTimestamp(oldest, {dateStyle: "medium", timeStyle: "short"})}</p>}
                {rows?.length === 0 && <p>No cases match these filters.</p>}
                {rows?.map(item => <button key={item.reference} type="button" disabled={busy}
                    aria-pressed={reference === item.reference}
                    className={`block min-h-14 w-full rounded-xl border p-3 text-left ${reference === item.reference ? "border-[#7a1625] bg-rose-50" : "bg-white"}`}
                    onClick={() => {setReference(item.reference); setMessage(""); setError("");}}>
                    <span className="block font-bold">{categories[item.category]} {item.orderNumber ?? ""}</span>
                    <span className="text-sm">{states[item.state]} · {item.priority === "URGENT" ? "Urgent" : "Normal"}
                        {item.backupRequired ? " · Needs backup" : ""}</span>
                </button>)}
                <div className="flex gap-2">
                    {offset > 0 && <button className={button} disabled={busy} onClick={() => setOffset(value => value - 30)}>Previous</button>}
                    {rows?.length === 30 && <button className={button} disabled={busy} onClick={() => setOffset(value => value + 30)}>Next</button>}
                </div>
            </section>
            {selected && detail && <section className="space-y-4 rounded-xl border bg-white p-4" aria-label="Selected case">
                <div>
                    <h2 className="text-xl font-bold">{categories[selected.category]}</h2>
                    <p className="break-all text-sm">{selected.reference}</p>
                    <p className="text-sm">{states[selected.state]} · {selected.assignedStaffId === staffId
                        ? "Assigned to you" : selected.assignedStaffId ? "Assigned to another staff member" : "Unassigned"}</p>
                </div>
                <ol className="space-y-3">{detail.history.map(item => <li key={item.id}
                    className={`rounded-lg border p-3 ${item.internal ? "bg-amber-50" : "bg-stone-50"}`}>
                    <strong>{actions[item.action] ?? item.action}{item.internal ? " · Staff only" : ""}</strong>
                    <time dateTime={item.recordedAt} className="ml-2 text-sm">{formatBusinessTimestamp(item.recordedAt, {dateStyle: "medium", timeStyle: "short"})}</time>
                    {item.message && <p className="whitespace-pre-wrap break-words">{item.message}</p>}
                </li>)}</ol>
                {selected.state !== "RESOLVED" && selected.assignedStaffId !== staffId && (!selected.assignedStaffId || canTakeOver)
                    && <form onSubmit={event => void submit(event, "ASSIGN")}>
                        <button className={button} disabled={busy}>Assign to me</button>
                    </form>}
                {owner && selected.branchId === null && selected.state !== "RESOLVED" && <form className="flex flex-wrap items-end gap-2"
                    onSubmit={event => void submit(event, "ROUTE")}>
                    <label className="text-sm font-semibold">Route general case to branch
                        <select className={field} required disabled={busy} value={routeTo} onChange={event => setRouteTo(event.target.value)}>
                            <option value="">Select branch</option>
                            {branches.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
                        </select>
                    </label>
                    <button className={button} disabled={busy || !routeTo}>Send to branch</button>
                </form>}
                <form className="space-y-2" onSubmit={event => void submit(event, actionValue)}>
                    <label className="block text-sm font-semibold">Action
                        <select className={field} value={actionValue} disabled={busy}
                            onChange={event => setAction(event.target.value)}>
                            {options.map(value => <option key={value} value={value}>{actions[value]}</option>)}
                        </select>
                    </label>
                    <label className="block text-sm font-semibold">{actionValue === "NOTE" ? "Note for staff only" : "Message to customer"}
                        <textarea className="mt-1 block w-full rounded-lg border p-3" required maxLength={2000} rows={4}
                            disabled={busy} value={message} onChange={event => setMessage(event.target.value)} />
                    </label>
                    <button className={button} disabled={busy || !message.trim()}>{actions[actionValue]}</button>
                </form>
            </section>}
        </div>
    </main>;
}
