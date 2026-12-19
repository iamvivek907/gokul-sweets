"use client";

import {useEffect, useRef, useState} from "react";
import {adminFetch} from "@/services/adminApi";

type Rider = {riderId: number; name: string; active: boolean; presence: string; zones: string[]};

/** Branch-scoped rider device approvals and live dispatch presence. */
export default function RiderDeviceRoster({path, authorization, canManage}: {path: string; authorization: string; canManage: boolean}) {
    const [riders, setRiders] = useState<Rider[]>([]);
    const [credential, setCredential] = useState<{username: string; token: string} | null>(null);
    const [message, setMessage] = useState("");
    const [busy, setBusy] = useState(false);
    const [available, setAvailable] = useState(false);
    const scope = useRef<AbortController | null>(null);
    const endpoint = path + "/rider-devices";

    useEffect(() => {
        const controller = new AbortController();
        scope.current = controller;
        let loading = false;
        async function load() {
            if (loading || document.visibilityState !== "visible") return;
            loading = true;
            try {
                const response = await adminFetch(endpoint, authorization, {signal: controller.signal});
                if (response.status === 404) return;
                if (!response.ok) throw new Error("Roster unavailable");
                const value = await response.json() as Rider[];
                if (!controller.signal.aborted) {setRiders(value); setAvailable(true);}
            } catch {
                if (!controller.signal.aborted) {
                    setRiders([]);
                    setMessage("Rider presence is unavailable. Refresh before dispatching.");
                }
            } finally {loading = false;}
        }
        void load();
        const timer = window.setInterval(() => void load(), 10000);
        return () => {controller.abort(); window.clearInterval(timer);};
    }, [endpoint, authorization]);

    async function change(rider: Rider, action: "approve" | "revoke" | "suspend" | "reactivate") {
        const controller = scope.current;
        if (!controller || controller.signal.aborted || busy) return;
        if (action === "suspend" && !window.confirm("Suspend this rider and revoke their device? Resolve any active delivery first.")) return;
        setBusy(true);
        setMessage("");
        setCredential(null);
        try {
            const response = await adminFetch(endpoint + "/" + rider.riderId + (action === "suspend" ? "?suspend=true" : action==="reactivate"?"/reactivate":""), authorization, {
                method: action === "approve" || action==="reactivate" ? "POST" : "DELETE", signal: controller.signal
            });
            if (!response.ok) throw new Error("Action unavailable");
            if (action === "approve") {
                const result = await response.json() as {token: string; username: string};
                if (!controller.signal.aborted) setCredential(result);
            }
            if (!controller.signal.aborted) {
                setRiders(current => current.map(row => row.riderId === rider.riderId ? {
                    ...row, presence: action === "approve" ? "OFF_DUTY" : action === "suspend" ? "SUSPENDED" : "REVOKED",
                    active: action==="reactivate" || (action !== "suspend" && row.active)
                } : row));
                setMessage("Rider device updated.");
            }
        } catch {
            if (!controller.signal.aborted) setMessage("Could not confirm the change. Check the roster before retrying.");
        } finally {if (!controller.signal.aborted) setBusy(false);}
    }

    if (!available && !message) return null;
    return <section className="rounded-xl border bg-white p-4">
        <h2 className="text-xl font-bold">Rider onboarding and shifts</h2>
        <p className="my-2 text-sm text-stone-700">Add the rider to this branch, approve their phone, then share the sign-in details directly. Ask the rider to allow precise location before going online.</p>
        {message && <p role="status" className="text-sm">{message}</p>}
        {credential && <div className="my-3 rounded-lg border border-emerald-200 bg-emerald-50 p-4">
            <h3 className="mb-2 font-bold">Phone approved</h3>
            <p className="mb-2">Username <strong>{credential.username}</strong></p>
            <label htmlFor="rider-token">Device password</label>
            <input id="rider-token" value={credential.token} readOnly autoComplete="off" className="my-2 block w-full rounded border p-2 font-mono" />
            <button className="min-h-11 rounded border px-3" onClick={() => setCredential(null)}>Hide sign-in details</button>
        </div>}
        {riders.map(rider => <div key={rider.riderId} className="flex flex-wrap items-center gap-2 border-t py-3">
            <div className="min-w-48 flex-1">
                <strong>{rider.name}</strong><p className="text-sm">{rider.presence.replaceAll("_", " ")}</p>
                <p className="text-sm">{rider.zones?.join(", ") || "No available zone windows"}</p>
            </div>
            {canManage && rider.active && <><button disabled={busy} className="min-h-11 rounded border px-3" onClick={() => void change(rider, "approve")}>Approve phone</button>
                <button disabled={busy} className="min-h-11 rounded border px-3" onClick={() => void change(rider, "revoke")}>Revoke</button>
                <button disabled={busy} className="min-h-11 rounded border px-3" onClick={() => void change(rider, "suspend")}>Suspend</button></>}
            {canManage && !rider.active && <button disabled={busy} className="min-h-11 rounded border px-3" onClick={()=>void change(rider,"reactivate")}>Reactivate rider</button>}
        </div>)}
        {!riders.length && <p className="text-sm">No roster entries available.</p>}
    </section>;
}
