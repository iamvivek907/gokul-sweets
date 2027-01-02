"use client";

import {useEffect, useRef, useState, type FormEvent} from "react";
import WorkforcePhoneRegistration from "@/components/admin/WorkforcePhoneRegistration";
import {useAdminAuth} from "@/contexts/AdminAuthContext";
import {adminFetch} from "@/services/adminApi";
import {listDeliveryZones, type DeliveryZone} from "@/services/adminDeliveryZonesApi";
import {listDeliveryWindows, type DeliveryWindow} from "@/services/adminDeliveryCapacityApi";

type Rider = {riderId: number; name: string; active: boolean; presence: string; zones: string[]};
type Approval = {name: string; username: string; token: string};
const field = "mt-1 min-h-11 w-full rounded-lg border border-stone-300 bg-white px-3 text-stone-900";
const outline = "min-h-11 rounded-lg border border-stone-300 bg-white px-3 font-semibold disabled:opacity-50";
const primary = "min-h-11 rounded-lg bg-[#7a1625] px-4 font-semibold text-white disabled:opacity-50";
const presence: Record<string, string> = {
    ACTIVE: "Online", STALE: "Connection stale", OFF_DUTY: "Offline", PAUSED: "Paused",
    NOT_ENROLLED: "Phone approval needed", MANUAL: "Phone approval needed",
    REVOKED: "Phone revoked", SUSPENDED: "Suspended", EXPIRED: "Phone approval expired",
};

export default function RiderDeviceRoster({path, branchId, authorization, canManage, onZoneSetup}: {
    path: string; branchId: number; authorization: string; canManage: boolean; onZoneSetup: () => void;
}) {
    const {profile} = useAdminAuth();
    const [riders, setRiders] = useState<Rider[]>([]);
    const [step, setStep] = useState(1);
    const [selectedId, setSelectedId] = useState<number>();
    const [credential, setCredential] = useState<Approval>();
    const [showPassword, setShowPassword] = useState(false);
    const [name, setName] = useState("");
    const [search, setSearch] = useState("");
    const [filter, setFilter] = useState<"all"|"online"|"approval"|"inactive">("all");
    const [message, setMessage] = useState("");
    const [error, setError] = useState("");
    const [busy, setBusy] = useState(false);
    const [phoneRevision, setPhoneRevision] = useState(0);
    const [phoneBusy, setPhoneBusy] = useState(false);
    const [available, setAvailable] = useState<boolean>();
    const scope = useRef<AbortController | null>(null);
    const revision = useRef(0);
    const endpoint = path + "/rider-devices";

    useEffect(() => {
        const controller = new AbortController();
        scope.current = controller;
        let loading = false;
        async function load() {
            if (loading || document.visibilityState !== "visible") return;
            loading = true;
            const snapshot = revision.current;
            try {
                const response = await adminFetch(endpoint, authorization, {signal: controller.signal});
                if (response.status === 404) {
                    if (!controller.signal.aborted) setAvailable(false);
                    return;
                }
                if (!response.ok) throw new Error();
                const value = await response.json() as Rider[];
                if (!controller.signal.aborted && revision.current === snapshot) {
                    setRiders(value);
                    setAvailable(true);
                    setError(current => current === "Could not refresh the rider roster." ? "" : current);
                }
            } catch {
                if (!controller.signal.aborted) setError("Could not refresh the rider roster.");
            } finally {loading = false;}
        }
        void load();
        const timer = window.setInterval(() => void load(), 10000);
        return () => {controller.abort(); window.clearInterval(timer);};
    }, [endpoint, authorization]);

    async function add(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();
        const controller = scope.current;
        if (!controller || controller.signal.aborted || busy || name.trim().length < 2) return;
        revision.current++;
        setBusy(true);
        setError("");
        setMessage("");
        try {
            const response = await adminFetch(path + "/riders", authorization, {
                method: "POST", headers: {"Content-Type": "application/json"}, signal: controller.signal,
                body: JSON.stringify({name: name.trim()}),
            });
            if (!response.ok) throw new Error();
            const added = await response.json() as {id: number; displayName: string};
            if (controller.signal.aborted) return;
            revision.current++;
            setRiders(current => [...current.filter(row => row.riderId !== added.id),
                {riderId: added.id, name: added.displayName, active: true, presence: "NOT_ENROLLED", zones: []}]);
            setSelectedId(added.id);
            setSearch("");setFilter("all");
            setName("");
            setMessage(`${added.displayName} added. Register their mobile number for SMS sign-in, or use device approval.`);
            setStep(2);
        } catch {
            if (!controller.signal.aborted) setError("Could not confirm the rider was added. Check the roster before retrying.");
        } finally {
            if (!controller.signal.aborted) setBusy(false);
        }
    }

    async function change(rider: Rider, action: "approve" | "revoke" | "suspend" | "reactivate") {
        const controller = scope.current;
        if (!controller || controller.signal.aborted || busy || phoneBusy) return;
        if (action === "suspend" && !window.confirm("Suspend this rider and revoke their phone? Resolve any active delivery first.")) return;
        if (action === "revoke" && !window.confirm("Revoke access on this rider’s phone?")) return;
        if (action === "approve" && !["NOT_ENROLLED", "MANUAL", "EXPIRED", "REVOKED"].includes(rider.presence)
            && !window.confirm("Issue new sign-in details and replace any existing phone approval?")) return;
        revision.current++;
        setBusy(true);
        setMessage("");
        setError("");
        setCredential(undefined);
        setShowPassword(false);
        try {
            const response = await adminFetch(endpoint + "/" + rider.riderId + (action === "suspend" ? "?suspend=true" : action === "reactivate" ? "/reactivate" : ""), authorization, {
                method: action === "approve" || action === "reactivate" ? "POST" : "DELETE", signal: controller.signal
            });
            if (!response.ok) throw new Error();
            const approved = action === "approve" ? await response.json() as {token: string; username: string} : undefined;
            if (controller.signal.aborted) return;
            revision.current++;
            if (approved) setCredential({...approved, name: rider.name});
            setRiders(current => current.map(row => row.riderId === rider.riderId ? {
                ...row, presence: action === "approve" ? "OFF_DUTY" : action === "suspend" ? "SUSPENDED" : "REVOKED",
                active: action === "reactivate" || (action !== "suspend" && row.active),
            } : row));
            if (action === "revoke" || action === "suspend" || action === "reactivate") setPhoneRevision(value => value + 1);
            setMessage(approved ? "Phone approved. Give the rider their sign-in details." : "Rider access updated.");
        } catch {
            if (!controller.signal.aborted) {
                if (action === "revoke" || action === "suspend" || action === "reactivate") setPhoneRevision(value => value + 1);
                setError("Could not confirm the change. Check the roster before retrying.");
            }
        } finally {
            if (!controller.signal.aborted) setBusy(false);
        }
    }

    const selected = riders.find(rider => rider.riderId === selectedId);
    const needsApproval = (rider: Rider) => rider.active && ["NOT_ENROLLED","MANUAL","EXPIRED","REVOKED"].includes(rider.presence);
    const visible = riders.filter(rider => rider.name.toLowerCase().includes(search.trim().toLowerCase())
        && (filter==="all" || (filter==="online"&&rider.presence==="ACTIVE") || (filter==="approval"&&needsApproval(rider)) || (filter==="inactive"&&!rider.active)));

    return <section id="rider-onboarding" className="scroll-mt-6 space-y-4 rounded-2xl border border-stone-200 bg-white p-4 sm:p-6">
        <div>

            <h2 className="text-xl font-bold text-stone-900">{["Riders", "Rider access", "Individual availability"][step - 1]}</h2>
            {step === 1 && <p className="mt-1 text-sm text-stone-700">Register each rider’s mobile number for SMS sign-in. Device approval is an alternative. Set regular working hours under Coverage & schedule; use individual availability only for exceptions.</p>}
        </div>
        {message && <p role="status" className="rounded-lg bg-emerald-50 p-3 text-sm text-emerald-900">{message}</p>}
        {error && <p role="alert" className="rounded-lg bg-red-50 p-3 text-sm text-red-900">{error}</p>}
        {available === false && <p className="text-sm text-stone-700">Rider device onboarding is unavailable for this deployment.</p>}
        {available === undefined && !error && <p role="status">Loading riders…</p>}
        {step === 1 && available && <div className="grid grid-cols-3 gap-2 text-center">
            <div className="rounded-lg bg-emerald-50 p-2"><strong className="block text-xl text-emerald-900">{riders.filter(r=>r.presence==="ACTIVE").length}</strong><span className="text-xs text-emerald-900">Online</span></div>
            <div className="rounded-lg bg-stone-100 p-2"><strong className="block text-xl text-stone-900">{riders.filter(r=>r.active&&r.presence!=="ACTIVE").length}</strong><span className="text-xs text-stone-700">Not online</span></div>
            <div className="rounded-lg bg-stone-100 p-2"><strong className="block text-xl text-stone-900">{riders.filter(r=>!r.active).length}</strong><span className="text-xs text-stone-700">Inactive</span></div>
        </div>}
        {step === 1 && canManage && available && <form onSubmit={add} className="flex flex-col items-stretch gap-3 rounded-xl bg-[#fff7f2] p-4 sm:flex-row sm:items-end">
            <label className="flex-1 text-sm font-semibold">Rider name
                <input autoComplete="off" className={field} placeholder="Full name shown to dispatchers" value={name}
                    onChange={event => setName(event.target.value)} required minLength={2} maxLength={100} />
            </label>
            <button className={primary} disabled={busy || name.trim().length < 2}>{busy ? "Saving…" : "Add rider"}</button>
        </form>}
        {available && <div className="space-y-4">
            {step === 1 && <div className="min-w-0 space-y-3">
                <div className="grid gap-2 sm:grid-cols-2">
                <label className="block min-w-0 text-sm font-semibold">Find a rider
                    <input type="search" className={field} value={search} onChange={event => setSearch(event.target.value)} />
                </label>
                <label className="block min-w-0 text-sm font-semibold">Rider status
                    <select value={filter} className={field} onChange={event=>setFilter(event.target.value as typeof filter)}>
                        <option value="all">All riders</option><option value="online">Online</option><option value="approval">Needs phone approval</option><option value="inactive">Inactive</option>
                    </select>
                </label></div>
                {visible.length === 0 && <p className="rounded-lg border border-dashed p-4 text-sm text-stone-700">{riders.length ? "No riders match your search." : "No riders have been added to this branch."}</p>}
                <ul className="max-h-80 space-y-2 overflow-y-auto">
                    {visible.map(rider => <li key={rider.riderId}>
                        <button type="button" aria-pressed={selectedId === rider.riderId} disabled={busy || phoneBusy}
                            onClick={() => {setSelectedId(rider.riderId);setCredential(undefined);setShowPassword(false);setError("");setMessage("");setStep(2);}}
                            className={`flex min-h-14 w-full flex-wrap items-center justify-between gap-2 rounded-lg border p-3 text-left ${selectedId === rider.riderId ? "border-[#7a1625] bg-[#fff7f2]" : "border-stone-200 bg-white"}`}>
                            <span className="min-w-0"><strong className="block break-words">{rider.name}</strong><small className="text-stone-700">{rider.zones?.length ? `${rider.zones.length} active zone assignments` : "No active windows"}</small></span>
                            <span className={`rounded-full px-2 py-1 text-xs font-semibold ${rider.presence === "ACTIVE" ? "bg-emerald-100 text-emerald-900" : "bg-stone-100 text-stone-800"}`}>
                                {presence[rider.presence] ?? rider.presence.replaceAll("_", " ").toLowerCase()}
                            </span>
                        </button>
                    </li>)}
                </ul>
            </div>}
            {step > 1 && selected && <div className="min-w-0 space-y-4 rounded-xl border border-stone-200 p-4">
                <div><h3 className="break-words text-lg font-bold">{selected.name}</h3><p className="text-sm text-stone-700">Rider #{selected.riderId}</p></div>
                {selected.active && profile?.roleName === "OWNER_ADMIN" && <WorkforcePhoneRegistration
                    key={`${selected.riderId}:${phoneRevision}`} role="rider" account={selected.riderId}
                    branches={[{id: branchId, name: "Current branch"}]} authorization={authorization} blocked={busy} onBusyChange={setPhoneBusy}/>}
                {step === 2 && <div>
                    <h4 className="font-semibold">Phone access · {presence[selected.presence] ?? selected.presence}</h4>
                    <p className="mt-1 text-sm text-stone-700">The rider signs in once and allows precise location. A fresh approval is only needed for a new or revoked phone.</p>
                    {canManage && <div className="mt-2 flex flex-wrap gap-2">
                        {selected.active ? <>
                            {needsApproval(selected) && <button className={primary} disabled={busy || phoneBusy} onClick={() => void change(selected, "approve")}>Approve phone</button>}
                            <details>
                                <summary className="flex min-h-11 cursor-pointer items-center rounded-lg border px-3 font-semibold">Manage access</summary>
                                <div className="mt-2 flex flex-wrap gap-2">
                                    {!needsApproval(selected) && <><button className={outline} disabled={busy || phoneBusy} onClick={() => void change(selected, "approve")}>Replace phone approval</button>
                                    <button className={outline} disabled={busy || phoneBusy} onClick={() => void change(selected, "revoke")}>Revoke phone</button></>}
                                    <button className={outline} disabled={busy || phoneBusy} onClick={() => void change(selected, "suspend")}>Suspend rider</button>
                                </div>
                            </details>
                        </> : <button className={outline} disabled={busy || phoneBusy} onClick={() => void change(selected, "reactivate")}>Reactivate rider</button>}
                    </div>}
                </div>}
                {step === 2 && credential && <div className="space-y-2 rounded-lg border border-emerald-200 bg-emerald-50 p-3">
                    <p className="font-bold text-emerald-950">Sign-in details for {credential.name}</p><p className="text-sm text-emerald-950">Share privately with the rider now. This password is only displayed here once.</p>
                    <p className="break-all text-sm">Username <strong>{credential.username}</strong></p>
                    <label className="block text-sm font-semibold">Device password
                        <input className={field} type={showPassword ? "text" : "password"} readOnly autoComplete="off" value={credential.token}/>
                    </label>
                    <div className="flex flex-wrap gap-2">
                        <button className={outline} onClick={() => setShowPassword(value => !value)}>{showPassword ? "Hide password" : "Show password"}</button>
                        <button className={outline} onClick={() => {setCredential(undefined);setShowPassword(false);}}>Done</button>
                    </div>
                </div>}
                {step === 3 && <div>
                    <p className="text-sm text-stone-700">{selected.zones?.join(", ") || "No active zone windows assigned yet."}</p>
                    {canManage && selected.active && <RiderWindowForm key={selected.riderId} rider={selected} path={path}
                        branchId={branchId} authorization={authorization} onZoneSetup={onZoneSetup}/>}
                </div>}
                <div className="flex flex-wrap gap-3">
                    <button className={outline} disabled={busy || phoneBusy} onClick={() => {
                        setCredential(undefined);setShowPassword(false);setMessage("");setError("");setStep(step - 1);
                    }}>{step === 2 ? "Done" : "Back"}</button>
                    {step === 2 && canManage && <button className={outline} disabled={busy || phoneBusy} onClick={()=>{setCredential(undefined);setShowPassword(false);onZoneSetup();}}>Recurring schedules</button>}
                    {step === 2 && <button className={primary} disabled={busy || phoneBusy || !selected.active ||
                        ["NOT_ENROLLED", "MANUAL", "EXPIRED", "REVOKED"].includes(selected.presence)}
                        onClick={() => {setCredential(undefined);setShowPassword(false);setMessage("");setStep(3);}}>
                        Manage individual availability
                    </button>}
                </div>
            </div>}
        </div>}
    </section>;
}

function isOpenWindow(window: DeliveryWindow) {
    const ends = new Date(`${window.serviceDate}T${window.endsAt}+05:30`);
    return !window.paused && ends.getTime() > Date.now();
}

function RiderWindowForm({rider, path, branchId, authorization, onZoneSetup}: {
    rider: Rider; path: string; branchId: number; authorization: string; onZoneSetup: () => void;
}) {
    const [zones, setZones] = useState<DeliveryZone[]>();
    const [zoneId, setZoneId] = useState("");
    const [windows, setWindows] = useState<DeliveryWindow[]>();
    const [windowId, setWindowId] = useState("");
    const [message, setMessage] = useState("");
    const [error, setError] = useState("");
    const [busy, setBusy] = useState(false);

    useEffect(() => {
        const request = new AbortController();
        void listDeliveryZones(branchId, authorization, request.signal).then(rows => {
            if (!request.signal.aborted) setZones(rows.filter(zone => zone.active && !zone.riderPaused));
        }).catch(() => {if (!request.signal.aborted) setError("Could not load delivery zones.");});
        return () => request.abort();
    }, [branchId, authorization]);

    useEffect(() => {
        if (!zoneId) return;
        const request = new AbortController();
        void listDeliveryWindows(branchId, Number(zoneId), authorization, request.signal).then(rows => {
            if (!request.signal.aborted) setWindows(rows.filter(isOpenWindow));
        }).catch(() => {if (!request.signal.aborted) setError("Could not load delivery windows.");});
        return () => request.abort();
    }, [zoneId, branchId, authorization]);

    async function save(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();
        if (!windowId || busy) return;
        const window = windows?.find(item => String(item.id) === windowId);
        if (!window || !isOpenWindow(window)) {
            setWindows(items => items?.filter(isOpenWindow));
            setWindowId("");
            setMessage("");
            setError("That delivery window has ended. Choose a later window.");
            return;
        }
        setBusy(true);
        setError("");
        setMessage("");
        try {
            const response = await adminFetch(`${path}/riders/${rider.riderId}/windows/${windowId}`, authorization, {
                method: "PUT", headers: {"Content-Type": "application/json"}, body: JSON.stringify({available: true}),
            });
            if (!response.ok) throw new Error();
            setMessage(`${rider.name} is available for this window.`);
        } catch {
            setError("Could not save rider availability. Check that the window is open and retry.");
        } finally {setBusy(false);}
    }

    return <form className="mt-3 space-y-3" onSubmit={save}>
            {error && <p role="alert" className="text-sm text-red-800">{error}</p>}
            {message && <p role="status" className="text-sm text-emerald-900">{message}</p>}
            {!zones && !error && <p role="status" className="text-sm">Loading zones…</p>}
            {zones?.length === 0 && <p className="text-sm">No active delivery zones. <button type="button" className="font-semibold underline" onClick={onZoneSetup}>Set up a delivery zone</button>.</p>}
            {Boolean(zones?.length) && <label className="block text-sm font-semibold">Delivery zone
                <select aria-label="Delivery zone" className={field} required value={zoneId} disabled={busy} onChange={event => {
                    setZoneId(event.target.value);setWindowId("");setWindows(undefined);setError("");setMessage("");
                }}><option value="">Choose zone</option>
                    {zones?.map(zone => <option key={zone.id} value={zone.id}>{zone.locality} · {zone.postalCode}</option>)}
                </select>
            </label>}
            {zoneId && !windows && !error && <p role="status" className="text-sm">Loading windows…</p>}
            {windows?.length === 0 && <p className="text-sm">This zone has no open windows. <button type="button" className="font-semibold underline" onClick={onZoneSetup}>Set up a delivery window</button>.</p>}
            {Boolean(windows?.length) && <label className="block text-sm font-semibold">Delivery window (IST)
                <select aria-label="Delivery window (IST)" className={field} required value={windowId} disabled={busy} onChange={event => {setWindowId(event.target.value);setMessage("");}}>
                    <option value="">Choose date and time</option>
                    {windows?.map(window => <option key={window.id} value={window.id}>{window.serviceDate} · {window.startsAt.slice(0, 5)}–{window.endsAt.slice(0, 5)}</option>)}
                </select>
            </label>}
            <button className={primary} disabled={busy || !windowId}>{busy ? "Saving…" : "Assign window"}</button>
    </form>;
}
