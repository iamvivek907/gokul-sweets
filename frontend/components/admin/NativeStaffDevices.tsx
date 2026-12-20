"use client";

import {useEffect, useRef, useState} from "react";
import {adminFetch} from "@/services/adminApi";

type Device = {id: string; staffId: number; expiresAt: string};
const endpoint = "/api/admin/auth/device-sessions";

/** Enrollment credentials live only in the currently selected account and branch's UI. */
export default function NativeStaffDevices({branchId, authorization, canManage}: {branchId: number; authorization: string; canManage: boolean}) {
    const [devices, setDevices] = useState<Device[]>([]);
    const [credential, setCredential] = useState<{username: string; token: string} | null>(null);
    const [message, setMessage] = useState("");
    const [busy, setBusy] = useState(false);
    const [available, setAvailable] = useState(false);
    const scope = useRef<AbortController | null>(null);
    const path = endpoint + "?branchId=" + branchId;
    const managementPath = canManage ? `/api/admin/branches/${branchId}/staff-devices` : endpoint;
    const listPath = canManage ? managementPath : path;

    useEffect(() => {
        const controller = new AbortController();
        scope.current = controller;
        void adminFetch(listPath, authorization, {signal: controller.signal})
            .then(async response => {
                if (controller.signal.aborted) return;
                if (response.ok) {
                    const value = await response.json() as Device[];
                    if (!controller.signal.aborted) {setDevices(value); setAvailable(true);}
                } else if (response.status !== 404) {
                    setMessage("Device list unavailable.");
                }
            })
            .catch(() => {if (!controller.signal.aborted) setMessage("Device list unavailable.");});
        return () => {controller.abort();};
    }, [listPath, authorization]);

    async function change(device?: Device) {
        const controller = scope.current;
        if (!controller || controller.signal.aborted || busy) return;
        setBusy(true);
        setCredential(null);
        setMessage("");
        try {
            const response = await adminFetch(device ? managementPath + "/" + device.id : path, authorization, {
                method: device ? "DELETE" : "POST", signal: controller.signal
            });
            if (!response.ok) throw new Error("Action unavailable");
            if (!device) {
                const result = await response.json() as {device: Device; token: string; username: string};
                if (controller.signal.aborted) return;
                setCredential(result);
                setDevices(current => [result.device, ...current]);
            } else if (!controller.signal.aborted) {
                setDevices(current => current.filter(item => item.id !== device.id));
                setMessage("Device revoked.");
            }
        } catch {
            if (!controller.signal.aborted) setMessage("Could not confirm the device change. Refresh and check before repeating.");
        } finally {
            if (!controller.signal.aborted) setBusy(false);
        }
    }

    if (!available && !message) return <p role="status">Phone approval is unavailable for this account or deployment.</p>;
    return <section className="mb-4 rounded-xl border bg-white p-4">
        <h2 className="text-xl font-bold">Staff app devices</h2>
        <p className="my-2 text-sm">Create or select the branch staff account in Staff administration. Sign in with that account to approve its phone here, then share the app username and device password directly.</p>
        {available && <button disabled={busy} onClick={() => void change()} className="min-h-11 rounded-lg border px-4">Approve staff phone</button>}
        {credential && <div className="mt-3 rounded-lg border border-rose-200 bg-rose-50 p-4">
            <h3 className="mb-2 font-bold">Phone approved</h3>
            <p className="mb-2">Username <strong>{credential.username}</strong></p>
            <label htmlFor="staff-device-token">Device password</label>
            <input id="staff-device-token" className="my-2 block w-full rounded border p-2 font-mono" value={credential.token} readOnly autoComplete="off" />
            <button className="min-h-11 rounded border px-3" onClick={() => setCredential(null)}>Hide sign-in details</button>
        </div>}
        {devices.map(device => <div key={device.id} className="mt-3 flex flex-wrap items-center justify-between gap-2 border-t pt-2">
            <span className="text-sm">Staff #{device.staffId} · Device {device.id.slice(0, 8)} · expires {new Date(device.expiresAt).toLocaleString("en-IN", {timeZone: "Asia/Kolkata"})} IST</span>
            <button className="min-h-11 rounded border px-3" disabled={busy} onClick={() => void change(device)}>Revoke</button>
        </div>)}
        {message && <p role="status" className="mt-2 text-sm">{message}</p>}
    </section>;
}
