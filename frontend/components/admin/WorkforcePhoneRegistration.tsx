"use client";
import {useCallback, useEffect, useRef, useState} from "react";
import {adminFetch} from "@/services/adminApi";

type Branch = {id: number; name: string};

export default function WorkforcePhoneRegistration({role, account, branches, authorization, blocked = false, onBusyChange}: {
    role: "staff" | "rider"; account: number; branches: Branch[]; authorization: string; blocked?: boolean; onBusyChange?: (busy: boolean) => void;
}) {
    const [branch, setBranch] = useState(branches[0]?.id ?? 0);
    const [saving, setSaving] = useState(false);
    const reportBusy = useCallback((value: boolean) => {
        setSaving(value);
        onBusyChange?.(value);
    }, [onBusyChange]);
    const activeBranch = branches.some(item => item.id === branch) ? branch : branches[0]?.id;
    if (!activeBranch) return null;
    return <section className="space-y-3 rounded-xl border border-stone-200 bg-white p-4 text-stone-900">
        <div><h3 className="font-semibold">Mobile number sign-in</h3>
            <p className="mt-1 text-sm text-stone-700">Register a number for SMS sign-in. Only the registered account can sign in. Changing the number or branch revokes its previous OTP session.</p></div>
        {branches.length > 1 && <label className="block text-sm font-medium">Sign-in branch
            <select disabled={blocked || saving} value={activeBranch} onChange={event => setBranch(Number(event.target.value))} className="mt-1 min-h-11 w-full rounded-lg border border-stone-400 bg-white px-3">
                {branches.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
            </select>
        </label>}
        <PhoneEditor key={`${role}:${account}:${activeBranch}:${authorization}`} endpoint={`/api/admin/branches/${activeBranch}/workforce-otp/${role}/${account}`} authorization={authorization} blocked={blocked} onBusyChange={reportBusy}/>
    </section>;
}

function PhoneEditor({endpoint, authorization, blocked, onBusyChange}: {endpoint: string; authorization: string; blocked: boolean; onBusyChange?: (busy: boolean) => void}) {
    const [phone, setPhone] = useState("");
    const [saved, setSaved] = useState("");
    const [revision, setRevision] = useState<number>();
    const [ready, setReady] = useState(false);
    const [busy, setBusy] = useState(false);
    const [message, setMessage] = useState("");
    const [retry, setRetry] = useState(0);
    const scope = useRef<AbortController | null>(null);
    useEffect(() => {
        const controller = new AbortController();
        scope.current = controller;
        void (async () => {
            try {
                const response = await adminFetch(endpoint, authorization, {signal: controller.signal});
                if (!response.ok) throw new Error();
                const result = await response.json() as {phone?: unknown; revision?: unknown} | null;
                if (!result || typeof result.phone !== "string" || typeof result.revision !== "number" || !Number.isSafeInteger(result.revision) || result.revision < 0) throw new Error("Invalid registration response");
                if (!controller.signal.aborted) {
                    setPhone(result.phone); setSaved(result.phone); setRevision(result.revision); setReady(true); setMessage("");
                }
            } catch {if (!controller.signal.aborted) setMessage("Could not load mobile sign-in registration.");}
        })();
        return () => {controller.abort(); onBusyChange?.(false);};
    }, [endpoint, authorization, retry, onBusyChange]);
    async function save(remove: boolean) {
        const controller = scope.current;
        if (!controller || controller.signal.aborted || !ready || revision === undefined || busy || blocked) return;
        if (!remove && !/^(?:\+91)?[6-9]\d{9}$/.test(phone.trim())) {setMessage("Enter a valid Indian mobile number."); return;}
        if (remove && !window.confirm("Remove this number and revoke its OTP sign-in?")) return;
        setBusy(true); onBusyChange?.(true); setMessage("");
        try {
            const response = await adminFetch(endpoint, authorization, {method: "PUT", headers: {"Content-Type": "application/json"},
                body: JSON.stringify({phone: remove ? "" : phone.trim(), expectedRevision: revision}), signal: controller.signal});
            if (!response.ok) {
                if (!controller.signal.aborted) {
                    setReady(false);
                    setMessage(response.status === 409 ? "Registration changed, phone already registered, or account not eligible. Reload before retrying." : "Could not confirm registration. Reload before retrying.");
                }
                return;
            }
            const result = await response.json() as {phone?: unknown; revision?: unknown} | null;
            if (!result || typeof result.phone !== "string" || typeof result.revision !== "number" || !Number.isSafeInteger(result.revision) || result.revision < 0) throw new Error("Invalid registration response");
            if (!controller.signal.aborted) {setPhone(result.phone); setSaved(result.phone); setRevision(result.revision); setMessage(remove ? "Mobile sign-in removed." : "Mobile sign-in registered.");}
        } catch {if (!controller.signal.aborted) {setReady(false);setMessage("Could not confirm registration. Reload before retrying.");}}
        finally {if (!controller.signal.aborted) {setBusy(false);onBusyChange?.(false);}}
    }
    return <div className="space-y-2">
        <label className="block text-sm font-medium">Registered mobile
            <input type="tel" autoComplete="off" inputMode="tel" value={phone} disabled={!ready || busy || blocked} onChange={event => setPhone(event.target.value)}
                placeholder="9876543210" className="mt-1 min-h-11 w-full rounded-lg border border-stone-400 bg-white px-3 text-stone-900"/>
        </label>
        <div className="flex flex-wrap gap-2">
            <button type="button" disabled={!ready || busy || blocked || !phone.trim() || phone === saved} onClick={() => void save(false)} className="min-h-11 rounded-lg bg-[#7a1625] px-4 font-semibold text-white disabled:opacity-50">Save mobile number</button>
            {saved && <button type="button" disabled={!ready || busy || blocked} onClick={() => void save(true)} className="min-h-11 rounded-lg border border-stone-400 px-3 font-semibold">Remove sign-in</button>}
            {!ready && message && <button type="button" disabled={blocked} onClick={() => setRetry(value => value + 1)} className="min-h-11 underline">Retry</button>}
        </div>
        {message && <p role="status" className="text-sm text-stone-800">{message}</p>}
    </div>;
}
