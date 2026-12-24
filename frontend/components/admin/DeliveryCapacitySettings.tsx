"use client";
import RecurringDeliverySchedule from "./RecurringDeliverySchedule";
import {T} from "@/lib/language";
import {usePickupClock} from "@/hooks/usePickupClock";


import {useEffect, useRef, useState, type FormEvent} from "react";
import {listDeliveryWindows, saveDeliveryWindow, type DeliveryWindow} from "@/services/adminDeliveryCapacityApi";

export function DeliveryCapacitySettings({branchId, zoneId, authorization, onUnsavedChange}: {branchId: number; zoneId: number; authorization: string; onUnsavedChange?: (dirty: boolean) => void}) {
    const requestRef = useRef<AbortController | null>(null);
    const savingRef = useRef(false);
    const [refresh, setRefresh] = useState(0);
    const [loaded, setLoaded] = useState(false);
    const now = usePickupClock(loaded);
    const [windows, setWindows] = useState<DeliveryWindow[]>([]);
    const [date, setDate] = useState("");
    const [starts, setStarts] = useState("10:00");
    const [ends, setEnds] = useState("11:00");
    const [capacity, setCapacity] = useState(1);
    const [paused, setPaused] = useState(true);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");
    const [notice, setNotice] = useState("");
    const [recurringDirty, setRecurringDirty] = useState(false);
    const [manualDirty, setManualDirty] = useState(false);
    useEffect(() => {
        onUnsavedChange?.(recurringDirty || manualDirty || busy);
        return () => onUnsavedChange?.(false);
    }, [recurringDirty, manualDirty, busy, onUnsavedChange]);

    useEffect(() => {
        if (savingRef.current) return;
        const controller = new AbortController();
        requestRef.current = controller;
        listDeliveryWindows(branchId, zoneId, authorization, controller.signal)
            .then(next => {if (!controller.signal.aborted) {setWindows(next); setLoaded(true); setError("");}})
            .catch(failure => {if (!controller.signal.aborted) setError(failure instanceof Error ? failure.message : "Could not load windows.");});
        return () => controller.abort();
    }, [branchId, zoneId, authorization, refresh]);

    async function save(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();
        if (savingRef.current || !loaded || recurringDirty || starts >= ends) return;
        savingRef.current = true;
        requestRef.current?.abort();
        setBusy(true); setError(""); setNotice("");
        try {
            const updated = await saveDeliveryWindow(branchId, zoneId, authorization,
                {serviceDate: date, startsAt: starts, endsAt: ends, riderCapacity: capacity, paused});
            setWindows(current => [...current.filter(window => window.id !== updated.id), updated]
                .sort((a, b) => `${a.serviceDate}${a.startsAt}`.localeCompare(`${b.serviceDate}${b.startsAt}`)));
            setManualDirty(false);
            setNotice("Delivery window saved. Manage individual rider availability in Riders.");
        } catch (failure) {setError(failure instanceof Error ? failure.message : "Could not save window.");}
        finally {savingRef.current = false; setBusy(false); setRefresh(value => value + 1);}
    }

    return <div className="mt-6 space-y-3">
        <RecurringDeliverySchedule branchId={branchId} zoneId={zoneId} authorization={authorization} onGenerated={()=>setRefresh(value=>value+1)} onUnsavedChange={setRecurringDirty} disabled={busy || manualDirty}/>
        {error && <p role="alert" className="text-sm text-red-800">{error}</p>}
        {loaded && now > 0 && !error && !windows.some(window => !window.paused && window.reservedCount < window.riderCapacity
            && Date.parse(window.serviceDate + "T" + window.endsAt + "+05:30") > now) &&
            <p role="status" className="rounded-xl border border-amber-300 bg-amber-50 p-3 text-sm text-amber-950">No open upcoming delivery windows for this zone. Set a recurring schedule and assign rider availability before accepting delivery orders.</p>}
        <details className="rounded-xl border border-[#d8c9bd] bg-white p-4">
        <summary className="min-h-11 cursor-pointer font-bold">Individual delivery windows</summary>
        <h3 className="font-bold">Delivery windows (IST)</h3>
        <p className="mt-1 text-sm text-[#756763]">Choose a date, time and rider capacity. Open the window when dispatch can use it.</p>
        {notice && <p role="status" className="mt-2 text-[#17645b]">{notice}</p>}
        <div className="mt-3 flex flex-wrap gap-2">{windows.map(entry => <button type="button" key={entry.id}
            className="min-h-11 rounded-lg border px-3 text-sm" disabled={busy || recurringDirty || !loaded} onClick={() => {if (manualDirty && !window.confirm("Discard unsaved individual window changes?")) return;setManualDirty(false);setDate(entry.serviceDate);
                setStarts(entry.startsAt.slice(0, 5)); setEnds(entry.endsAt.slice(0, 5)); setCapacity(entry.riderCapacity); setPaused(entry.paused);}}>
            {entry.serviceDate} · {entry.startsAt.slice(0, 5)}–{entry.endsAt.slice(0, 5)} · {entry.paused ? "Paused" : `${entry.reservedCount}/${entry.riderCapacity} reserved`}
        </button>)}</div>
        <form onSubmit={save} onChange={()=>setManualDirty(true)} className="mt-4 grid gap-3 sm:grid-cols-2">
            <fieldset disabled={busy || recurringDirty || !loaded} className="contents">
            <label className="text-sm"><T text="Service date" /><input className="mt-1 min-h-11 w-full rounded-lg border p-2" type="date" required value={date}
                onChange={event => setDate(event.target.value)} /></label>
            <label className="text-sm">Rider capacity<input className="mt-1 min-h-11 w-full rounded-lg border p-2" type="number" min={1} max={1000} required value={capacity}
                onChange={event => setCapacity(Number(event.target.value))} /></label>
            <label className="text-sm">Start (IST)<input className="mt-1 min-h-11 w-full rounded-lg border p-2" type="time" required value={starts}
                onChange={event => setStarts(event.target.value)} /></label>
            <label className="text-sm">End (IST)<input className="mt-1 min-h-11 w-full rounded-lg border p-2" type="time" required value={ends}
                onChange={event => setEnds(event.target.value)} /></label>
            <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={paused}
                onChange={event => setPaused(event.target.checked)} />Paused</label>
            {starts >= ends && <p role="status" className="text-sm text-red-800 sm:col-span-2">End time must be after start time.</p>}
            {manualDirty && <button type="button" onClick={()=>{setManualDirty(false);setDate("");setStarts("10:00");setEnds("11:00");setCapacity(1);setPaused(true);}} className="min-h-11 rounded-lg border px-4 font-semibold">Discard changes</button>}
            <button type="submit" disabled={busy || recurringDirty || !loaded || starts >= ends} className="min-h-11 rounded-lg bg-[#7a1625] px-4 font-semibold text-white disabled:opacity-50">
                {busy ? "Saving..." : "Save delivery window"}</button>
            </fieldset>
        </form>
    </details></div>;
}
