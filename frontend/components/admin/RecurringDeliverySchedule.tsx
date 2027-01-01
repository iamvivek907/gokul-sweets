"use client";

import {useEffect, useRef, useState, type FormEvent} from "react";
import {adminFetch} from "@/services/adminApi";

type Template = {id: number; zoneId: number; startsAt: string; endsAt: string;
    weekdayMask: number; riderCapacity: number; active: boolean; riderIds: number[]; revision: number};
type Rider = {id: number; displayName: string; active: boolean};
type Draft = Omit<Template, "id" | "zoneId" | "revision">;
const days = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];
const field = "mt-1 min-h-11 w-full min-w-0 rounded-lg border border-stone-500 bg-white px-3 text-stone-900";
const empty: Draft = {startsAt: "10:00", endsAt: "11:00", weekdayMask: 127, riderCapacity: 1, active: true, riderIds: []};

export default function RecurringDeliverySchedule({branchId, zoneId, authorization, onGenerated, onUnsavedChange, disabled = false}: {
    branchId: number; zoneId: number; authorization: string; onGenerated: () => void; onUnsavedChange?: (dirty: boolean) => void; disabled?: boolean;
}) {
    const endpoint = `/api/admin/branches/${branchId}/delivery-zones/${zoneId}/recurring-windows`;
    const [templates, setTemplates] = useState<Template[]>([]);
    const [riders, setRiders] = useState<Rider[]>([]);
    const [available, setAvailable] = useState<boolean>();
    const [form, setForm] = useState<Draft>(empty);
    const [editing, setEditing] = useState(false);
    const [editingId, setEditingId] = useState<number | null>(null);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");
    const [message, setMessage] = useState("");
    const [revision, setRevision] = useState(0);
    const pending = useRef<AbortController | null>(null);
    const valid = !!form.startsAt && !!form.endsAt && form.startsAt < form.endsAt && !!form.weekdayMask && form.riderIds.length > 0 && Number.isInteger(form.riderCapacity) && form.riderCapacity >= 1 && form.riderCapacity <= form.riderIds.length;
    useEffect(() => {
        onUnsavedChange?.(editing || busy);
        return () => onUnsavedChange?.(false);
    }, [editing, busy, onUnsavedChange]);
    useEffect(() => () => pending.current?.abort(), []);
    useEffect(() => {
        const controller = new AbortController();
        void (async () => {
            try {
                const result = await adminFetch(endpoint, authorization, {signal: controller.signal});
                if (result.status === 404) {if (!controller.signal.aborted) setAvailable(false); return;}
                if (!result.ok) throw new Error();
                const list = await result.json() as Template[];
                const staff = await adminFetch(`/api/admin/branches/${branchId}/delivery-dispatch/riders`, authorization, {signal: controller.signal});
                if (!staff.ok) throw new Error();
                const roster = await staff.json() as Rider[];
                if (!controller.signal.aborted) {setTemplates(list); setRiders(roster); setAvailable(true);}
            } catch {if (!controller.signal.aborted) setError("Could not load recurring delivery settings.");}
        })();
        return () => controller.abort();
    }, [endpoint, branchId, authorization, revision]);

    async function save(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();
        if (disabled || pending.current || !valid) return;
        const controller = new AbortController();
        pending.current = controller;
        setBusy(true); setError(""); setMessage("");
        try {
            const response = await adminFetch(endpoint, authorization, {
                method: "PUT", signal: controller.signal, headers: {"Content-Type": "application/json"}, body: JSON.stringify(form)
            });
            if (!response.ok) throw new Error();
            const updated = await response.json() as Template;
            if (controller.signal.aborted) return;
            setTemplates(current => [...current.filter(item => item.id !== updated.id), updated].sort((a,b) => a.startsAt.localeCompare(b.startsAt)));
            setMessage(updated.active ? "Recurring schedule saved. Eligible new windows are generated automatically." : "Automatic generation stopped. Existing windows and orders are unchanged.");
            setEditing(false); onGenerated();
        } catch {if (!controller.signal.aborted) setError("Could not confirm the schedule. Check its hours, riders and capacity before retrying.");}
        finally {if (pending.current === controller) pending.current = null; if (!controller.signal.aborted) setBusy(false);}
    }
    async function recoverLegacy(item: Template) {
        if (disabled || pending.current || editing || !item.active) return;
        if (!window.confirm("Recover riders freed by removed zones in matching future older windows? This may increase capacity up to the saved schedule. Paused windows, explicit rider unavailability, existing reservations and windows edited under the new system are preserved.")) return;
        const controller = new AbortController();
        pending.current = controller;
        setBusy(true); setError(""); setMessage("");
        try {
            const response = await adminFetch(`${endpoint}/${item.id}/recover-legacy`, authorization, {
                method: "POST", signal: controller.signal, headers: {"Content-Type": "application/json"},
                body: JSON.stringify({expectedRevision: item.revision})
            });
            if (controller.signal.aborted) return;
            if (response.status === 409 || response.status === 404) {
                setTemplates([]); setAvailable(undefined);
                setError("The schedule changed. Review the refreshed schedule before trying recovery again.");
                setRevision(value => value + 1);
                return;
            }
            if (!response.ok) throw new Error();
            const count = await response.json() as number;
            if (controller.signal.aborted) return;
            setMessage(count > 0 ? `Recovered ${count} rider availability entries in older windows.` : "No eligible older rider availability needed recovery.");
            onGenerated();
        } catch {if (!controller.signal.aborted) setError("Could not confirm rider recovery. Refresh the windows before retrying.");}
        finally {if (pending.current === controller) pending.current = null; if (!controller.signal.aborted) setBusy(false);}
    }
    if (available === false) return null;
    return <section aria-label="Recurring delivery schedule" className="space-y-3 rounded-xl border border-stone-300 bg-white p-4">
        <div className="flex flex-wrap items-center justify-between gap-2">
            <div><h3 className="font-bold text-stone-900">Recurring delivery schedule</h3>
                <p className="mt-1 text-sm text-stone-700">Set up recurring arrival windows once. New windows are generated for the next seven days, within branch and zone hours. Each assigned rider can serve one order per window. Split a full shift into shorter windows and avoid overlapping assignments in other zones.</p></div>
            {available && <button type="button" disabled={disabled || busy || editing} onClick={() => {setForm(empty);setEditingId(null);setEditing(true);setMessage("");}}
                className="min-h-11 rounded-lg border border-[#7a1625] px-3 font-semibold text-[#7a1625]">Add recurring window</button>}
        </div>
        {error && <p role="alert" className="rounded-lg bg-red-50 p-3 text-sm text-red-900">{error}{available === undefined && <button type="button" className="ml-2 min-h-11 font-semibold underline" onClick={()=>{setError("");setRevision(value=>value+1);}}>Retry</button>}</p>}
        {message && <p role="status" className="rounded-lg bg-emerald-50 p-3 text-sm text-emerald-900">{message}</p>}
        {available === undefined && !error && <p role="status">Loading schedule…</p>}
        {available && !templates.length && <p className="text-sm text-stone-700">No recurring schedule yet. Add one to reduce daily setup.</p>}
        {templates.map(item => <div key={item.id} className="flex flex-wrap items-center justify-between gap-3 rounded-lg border border-stone-200 p-3">
            <div className="min-w-0"><strong>{item.startsAt.slice(0,5)}–{item.endsAt.slice(0,5)} IST</strong>
                <p className="text-sm text-stone-700">{days.filter((_,i) => item.weekdayMask & (1 << i)).join(", ")} · {item.riderCapacity} orders per window</p>
                <p className="text-sm text-stone-700">{item.riderIds.map(id => riders.find(r => r.id === id)?.displayName ?? "Unavailable rider").join(", ")}</p>
                <p className={item.active ? "text-sm font-semibold text-emerald-800" : "text-sm font-semibold text-stone-700"}>{item.active ? "Generating" : "Stopped"}</p></div>
            <button type="button" disabled={disabled || busy || editing} className="min-h-11 rounded-lg border px-4 font-semibold" onClick={() => {setEditingId(item.id);setForm({startsAt:item.startsAt.slice(0,5),endsAt:item.endsAt.slice(0,5),weekdayMask:item.weekdayMask,riderCapacity:item.riderCapacity,active:item.active,riderIds:item.riderIds});setEditing(true);setMessage("");}}>Edit</button>
            {item.active && <details className="basis-full text-sm text-stone-700">
                <summary className="min-h-11 cursor-pointer py-3 font-semibold">Recover older windows</summary>
                <p className="mb-2">If a duplicate zone was removed, restore its available riders to matching older windows after reviewing this schedule.</p>
                <button type="button" disabled={disabled || busy || editing} className="min-h-11 rounded-lg border border-stone-500 bg-white px-3 font-semibold text-stone-900 disabled:opacity-50" onClick={()=>void recoverLegacy(item)}>Recover available riders</button>
            </details>}
        </div>)}
        {editing && <form onSubmit={save} className="grid min-w-0 gap-3 rounded-xl bg-stone-50 p-3 sm:grid-cols-2">
            <label className="min-w-0 text-sm font-semibold">Start (IST)<input type="time" required disabled={busy} readOnly={editingId !== null} className={field} value={form.startsAt} onChange={e=>setForm({...form,startsAt:e.target.value})}/></label>
            <label className="min-w-0 text-sm font-semibold">End (IST)<input type="time" required disabled={busy} readOnly={editingId !== null} className={field} value={form.endsAt} onChange={e=>setForm({...form,endsAt:e.target.value})}/></label>
            <fieldset className="min-w-0 sm:col-span-2"><legend className="text-sm font-semibold">Repeat on</legend>
                <div className="mt-2 grid grid-cols-4 gap-2 sm:grid-cols-7">{days.map((day,i) => <label key={day} className="flex min-h-11 min-w-0 flex-col items-center justify-center gap-1 rounded-md border border-stone-400 bg-white px-1 text-xs">
                    <input type="checkbox" disabled={busy} checked={Boolean(form.weekdayMask & (1 << i))} onChange={e=>setForm({...form,weekdayMask:e.target.checked ? form.weekdayMask | (1<<i) : form.weekdayMask & ~(1<<i)})}/>{day}
                </label>)}</div>
            </fieldset>
            <fieldset className="min-w-0 sm:col-span-2"><legend className="text-sm font-semibold">Scheduled riders</legend>
                {!riders.some(r=>r.active) && <p className="text-sm text-stone-700">Register riders first.</p>}
                {riders.filter(r=>r.active || form.riderIds.includes(r.id)).map(r=><label key={r.id} className="flex min-h-11 items-center gap-2 text-sm">
                    <input type="checkbox" checked={form.riderIds.includes(r.id)} disabled={busy || (!r.active && !form.riderIds.includes(r.id))} onChange={e=>setForm({...form,riderIds:e.target.checked?[...form.riderIds,r.id]:form.riderIds.filter(id=>id!==r.id)})}/><span className="min-w-0 break-words">{r.displayName}{!r.active && " (inactive)"}</span>
                </label>)}
            </fieldset>
            <label className="text-sm font-semibold">Maximum orders per window<input type="number" disabled={busy} className={field} min={1} max={Math.max(1,form.riderIds.length)} required value={form.riderCapacity} onChange={e=>setForm({...form,riderCapacity:Number(e.target.value)})}/></label>
            <label className="flex min-h-11 items-center gap-2 text-sm font-semibold"><input type="checkbox" disabled={busy} checked={form.active} onChange={e=>setForm({...form,active:e.target.checked})}/> Generate automatically</label>
            <p className="text-sm text-stone-700 sm:col-span-2">To change hours, stop the old schedule and add a new one. Changes apply to newly generated windows only. Edit existing windows below to pause or change them; existing orders are not cancelled. Overlapping rider shifts are skipped.</p>
            {form.startsAt >= form.endsAt && <p role="status" className="text-sm text-red-800 sm:col-span-2">End time must be after start time.</p>}
            {!form.riderIds.length && <p className="text-sm text-stone-700 sm:col-span-2">Select at least one rider to save the schedule.</p>}
            <button type="submit" disabled={busy || !valid} className="min-h-11 rounded-lg bg-[#7a1625] px-4 font-semibold text-white disabled:bg-stone-200 disabled:text-stone-700">{busy ? "Saving…" : "Save recurring schedule"}</button>
            <button type="button" disabled={busy} onClick={()=>setEditing(false)} className="min-h-11 rounded-lg border px-4 font-semibold">Cancel</button>
        </form>}
    </section>;
}
