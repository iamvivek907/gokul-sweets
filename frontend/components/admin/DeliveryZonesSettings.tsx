"use client";

import {getBranch} from "@/services/branchApi";
import type {DeliveryPoint} from "@/components/location/DeliveryMap";
import {useEffect, useState, type FormEvent} from "react";
import {listDeliveryZones, listEligibleDeliveryProducts, removeDeliveryZone, saveDeliveryZone, type DeliveryZone, type EligibleDeliveryProduct, type ZoneConfiguration} from "@/services/adminDeliveryZonesApi";
import {DeliveryCapacitySettings} from "@/components/admin/DeliveryCapacitySettings";
import {useStorefrontFeatures} from "@/hooks/useStorefrontFeatures";
import {zoneConfigurationChanged} from "@/lib/deliveryZoneForm";
import {DeliveryBoundarySettings} from "@/components/admin/DeliveryBoundarySettings";

const maxZoneProducts = 5000;
const empty: ZoneConfiguration = {locality: "", postalCode: "", opensAt: "10:00", closesAt: "20:00",
    active: false, riderPaused: true, productIds: []};
const field = "mt-1 block min-h-11 w-full rounded-lg border border-stone-300 bg-white px-3 text-stone-900";
const secondary = "min-h-11 rounded-lg border border-stone-300 bg-white px-3 font-semibold disabled:opacity-50";

export function DeliveryZonesSettings({branchId, authorization, onUnsavedChange, onZonesChanged}: {branchId: number; authorization: string; onUnsavedChange?: (dirty: boolean) => void; onZonesChanged?: () => void}) {
    const features = useStorefrontFeatures();
    const [zones, setZones] = useState<DeliveryZone[]>([]);
    const [products, setProducts] = useState<EligibleDeliveryProduct[]>([]);
    const [form, setForm] = useState<ZoneConfiguration>(empty);
    const [baseline, setBaseline] = useState<ZoneConfiguration>(empty);
    const [zoneId, setZoneId] = useState<number>();
    const [conflict, setConflict] = useState(false);
    const [formOpen, setFormOpen] = useState(false);
    const [mapZone, setMapZone] = useState<DeliveryZone>();
    const [scheduleZone, setScheduleZone] = useState<DeliveryZone>();
    const [scheduleDirty, setScheduleDirty] = useState(false);
    const [productSearch, setProductSearch] = useState("");
    const [busy, setBusy] = useState(false);
    const [loaded, setLoaded] = useState(false);
    const [error, setError] = useState("");
    const [notice, setNotice] = useState("");
    const [reload, setReload] = useState(0);
    const [center, setCenter] = useState<DeliveryPoint>();
    useEffect(() => {
        const request = new AbortController();
        void getBranch(branchId, request.signal).then(branch => {
            if (!request.signal.aborted && branch.latitude != null && branch.longitude != null)
                setCenter({latitude: branch.latitude, longitude: branch.longitude});
        }).catch(() => { /* Existing boundary points can also center the map. */ });
        return () => request.abort();
    }, [branchId]);

    useEffect(() => {
        const controller = new AbortController();
        Promise.all([listDeliveryZones(branchId, authorization, controller.signal),
            listEligibleDeliveryProducts(branchId, authorization, controller.signal)])
            .then(([nextZones, menu]) => {
                if (!controller.signal.aborted) {setZones(nextZones);setProducts(menu);setLoaded(true);}
            })
            .catch(failure => {if (!controller.signal.aborted) setError(failure instanceof Error ? failure.message : "Could not load delivery settings.");});
        return () => controller.abort();
    }, [branchId, authorization, reload]);

    const dirty = formOpen && zoneConfigurationChanged(baseline, form);
    useEffect(() => {
        onUnsavedChange?.(dirty || scheduleDirty || busy);
        return () => onUnsavedChange?.(false);
    }, [dirty, scheduleDirty, busy, onUnsavedChange]);
    useEffect(() => {
        if (!dirty && !scheduleDirty && !busy) return;
        const beforeUnload = (event: BeforeUnloadEvent) => {event.preventDefault(); event.returnValue = "";};
        window.addEventListener("beforeunload", beforeUnload);
        return () => window.removeEventListener("beforeunload", beforeUnload);
    }, [dirty, scheduleDirty, busy]);
    function canLeave() {
        return !busy && (!(dirty || scheduleDirty) || window.confirm("Discard your unsaved delivery zone or schedule changes?"));
    }
    function edit(zone?: DeliveryZone, saved = false) {
        if (!saved && !canLeave()) return;
        setMapZone(undefined); setScheduleZone(undefined);
        setZoneId(zone?.id);
        setConflict(false);
        const next = zone ? {locality: zone.locality, postalCode: zone.postalCode, opensAt: zone.opensAt.slice(0, 5),
            closesAt: zone.closesAt.slice(0, 5), active: zone.active, riderPaused: zone.riderPaused, productIds: zone.productIds, expectedRevision: zone.revision} : empty;
        setBaseline(next); setForm(next);
        setFormOpen(true);
        setProductSearch("");
        setNotice("");
        setError("");
    }

    async function save(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();
        if (busy || conflict) return;
        if (form.productIds.length > maxZoneProducts) {
            setError("Select no more than 5,000 products per zone.");
            return;
        }
        if (form.opensAt >= form.closesAt) {
            setError("Closing time must be later than opening time.");
            return;
        }
        setBusy(true);
        setError("");
        setNotice("");
        try {
            const updated = await saveDeliveryZone(branchId, authorization, {
                ...form, locality: form.locality.trim(), postalCode: form.postalCode.trim(),
            }, zoneId);
            setZones(current => [...current.filter(zone => zone.id !== updated.id), updated]
                .sort((a, b) => a.locality.localeCompare(b.locality)));
            onZonesChanged?.();
            edit(updated, true);
            setNotice("Zone saved. Review coverage and configure recurring delivery hours and riders once.");
        } catch (failure) {
            const message = failure instanceof Error ? failure.message : "Could not save the delivery zone.";
            setError(message);
            if (zoneId !== undefined && message.includes("changed")) setConflict(true);
        } finally {setBusy(false);}
    }

    async function remove(zone: DeliveryZone) {
        if (!canLeave()) return;
        if (!window.confirm(`Remove "${zone.locality} · ${zone.postalCode}" from delivery setup? Existing orders and history will be preserved. This zone will stop accepting new orders.`)) return;
        setBusy(true);
        setError("");
        setNotice("");
        try {
            const removed = await removeDeliveryZone(branchId, authorization, zone.id, zone.revision);
            if (removed) {
                setZones(current => current.filter(item => item.id !== zone.id));
                onZonesChanged?.();
            } else {
                const latest = await listDeliveryZones(branchId, authorization);
                setZones(latest);
                onZonesChanged?.();
                if (latest.some(item => item.id === zone.id)) {
                    throw new Error("Could not remove this zone. Review the current delivery settings and try again.");
                }
            }
            setFormOpen(false);
            setZoneId(undefined);
            setMapZone(undefined);
            setScheduleZone(undefined);
            setNotice(removed ? "Delivery zone removed. Order history is preserved."
                : "This zone was already removed. Delivery zones refreshed.");
        } catch (failure) {
            const message = failure instanceof Error ? failure.message : "Could not remove this delivery zone.";
            setError(message);
            if (message.includes("changed")) setConflict(true);
        } finally {setBusy(false);}
    }

    const choices = products;
    const visible = choices.filter(product => product.productName.toLowerCase().includes(productSearch.trim().toLowerCase()));
    const eligibleIds = new Set(choices.map(product => product.productId));
    const selectedIds = new Set(form.productIds);
    const selectedEligible = choices.filter(product => selectedIds.has(product.productId)).length;
    const retired = form.productIds.filter(id => !eligibleIds.has(id));
    const selectedZone = zones.find(zone => zone.id === zoneId);
    return <section id="delivery-zones" className="mt-4 scroll-mt-28 space-y-4 rounded-xl border border-stone-200 bg-white p-4 sm:p-5" aria-label="Delivery zones">
        <div className="flex flex-wrap items-start justify-between gap-3">
            <div><h3 className="text-xl font-bold text-stone-900">Delivery zones</h3>
                <p className="mt-1 text-sm text-stone-700">Configure each service area once. Review its map, eligible products and recurring schedule.</p>
            </div>
            {loaded && <button type="button" className={secondary} disabled={busy} onClick={() => edit()}>New zone</button>}
        </div>
        {!loaded && !error && <p role="status" className="text-sm">Loading delivery zones…</p>}
        {error && <p role="alert" className="rounded-lg bg-red-50 p-3 text-sm text-red-900">{error}{" "}
            {conflict && <button type="button" disabled={busy} className="font-semibold underline" onClick={() => {
                if (!canLeave()) return;
                setFormOpen(false); setZoneId(undefined); setConflict(false); setError(""); setLoaded(false); setZones([]);
                setReload(value => value + 1);
            }}>Reload delivery zones</button>}
            {!loaded && <button type="button" className="font-semibold underline" onClick={() => {setError("");setReload(value => value + 1);}}>Retry</button>}
        </p>}
        {notice && <p role="status" className="rounded-lg bg-emerald-50 p-3 text-sm text-emerald-900">{notice}</p>}
        {loaded && zones.length === 0 && !formOpen && <p className="rounded-lg border border-dashed p-4 text-sm text-stone-700">This branch has no delivery zones. Select New zone to add one.</p>}
        {zones.length > 0 && <div className="grid grid-cols-2 gap-2 text-sm"><div className="rounded-lg bg-emerald-50 p-3 text-emerald-950"><strong className="block text-xl">{zones.filter(zone=>zone.active&&!zone.riderPaused).length}</strong>Enabled for riders</div><div className="rounded-lg bg-stone-100 p-3 text-stone-800"><strong className="block text-xl">{zones.filter(zone=>!zone.active||zone.riderPaused).length}</strong>Paused or disabled</div></div>}
        {zones.length > 0 && <ul className="grid gap-3 sm:grid-cols-2">{zones.map(zone => <li key={zone.id}>
            <button type="button" aria-pressed={zone.id === zoneId} disabled={busy} onClick={() => edit(zone)}
                className={`min-h-14 w-full rounded-lg border p-3 text-left ${zone.id === zoneId ? "border-[#7a1625] bg-[#fff7f2]" : "border-stone-200 bg-white"}`}>
                <div className="flex flex-wrap items-center justify-between gap-2">
                    <strong className="break-words capitalize">{zone.locality} · {zone.postalCode}</strong>
                    <span className={`rounded-full px-2 py-1 text-xs font-semibold ${zone.active && !zone.riderPaused ? "bg-emerald-100 text-emerald-900" : "bg-stone-100 text-stone-800"}`}>
                        {!zone.active ? "Disabled" : zone.riderPaused ? "Riders paused" : "Enabled · check schedule"}
                    </span>
                </div>
                <p className="mt-1 text-sm text-stone-700">{zone.opensAt.slice(0, 5)}–{zone.closesAt.slice(0, 5)} IST · {zone.productIds.length} products</p>
            </button>
            <div className="mt-1 flex flex-wrap gap-1">
            {features?.deliveryAddressBoundaries === true && <button type="button" className="mt-1 min-h-11 px-3 text-sm font-semibold text-[#7a1625] underline"
                disabled={busy} aria-label={`Coverage map for ${zone.locality}`}
                aria-expanded={mapZone?.id === zone.id} onClick={() => {
                    if (!canLeave()) return;
                    setMapZone(zone); setScheduleZone(undefined); setZoneId(zone.id); setFormOpen(false); setError(""); setNotice("");
                }}>Coverage map</button>}
            {features?.deliveryCapacity === true && <button type="button" className="min-h-11 rounded-lg px-3 text-sm font-semibold text-[#7a1625] underline" disabled={busy}
                aria-label={`Delivery schedule for ${zone.locality}`} aria-expanded={scheduleZone?.id === zone.id}
                onClick={()=>{if (!canLeave()) return;setScheduleZone(zone);setMapZone(undefined);setZoneId(zone.id);setFormOpen(false);setError("");setNotice("");}}>Schedule & riders</button>}
            <button type="button" className="min-h-11 rounded-lg px-3 text-sm font-semibold text-red-800 underline disabled:opacity-50"
                disabled={busy} aria-label={`Remove delivery zone ${zone.locality}`} onClick={() => void remove(zone)}>Remove zone</button>
            </div>
        </li>)}</ul>}
        {features?.deliveryAddressBoundaries === true && mapZone && <DeliveryBoundarySettings key={`boundary-${mapZone.id}`}
            branchId={branchId} zoneId={mapZone.id} label={`${mapZone.locality} · ${mapZone.postalCode}`}
            authorization={authorization} center={center} />}
        {formOpen && <form onSubmit={save} className="grid gap-4 rounded-xl bg-stone-50 p-4 sm:grid-cols-2">
            <h4 className="text-lg font-bold sm:col-span-2">{selectedZone ? "Edit delivery zone" : "New delivery zone"}</h4>
            {dirty && <p className="rounded-lg bg-amber-50 p-3 text-sm font-semibold text-amber-950 sm:col-span-2" role="status">Unsaved changes</p>}
            <label className="text-sm font-semibold">Locality<input className={field} required minLength={2} maxLength={120}
                disabled={busy} value={form.locality} readOnly={Boolean(selectedZone)}
                onChange={event => setForm(current => ({...current, locality: event.target.value}))} /></label>
            <label className="text-sm font-semibold">Six-digit PIN<input className={field} required pattern="[0-9]{6}" inputMode="numeric"
                disabled={busy} value={form.postalCode} readOnly={Boolean(selectedZone)}
                onChange={event => setForm(current => ({...current, postalCode: event.target.value}))} /></label>
            <label className="text-sm font-semibold">Opens (IST)<input className={field} required type="time" disabled={busy} value={form.opensAt}
                onChange={event => setForm(current => ({...current, opensAt: event.target.value}))} /></label>
            <label className="text-sm font-semibold">Closes (IST)<input className={field} required type="time" disabled={busy} value={form.closesAt}
                onChange={event => setForm(current => ({...current, closesAt: event.target.value}))} /></label>
            <fieldset disabled={busy} className="min-w-0 sm:col-span-2"><legend className="text-sm font-semibold">Delivery menu · {selectedEligible} of {choices.length} eligible products selected</legend>
                <p className="mt-1 text-sm text-stone-700">Choose all current eligible dishes at once, or select individual dishes. Stock, item service hours and delivery rules still apply at checkout.</p>
                <div className="mt-2 flex flex-wrap gap-2">
                    <button type="button" className={secondary} disabled={!choices.length || selectedEligible === choices.length && retired.length === 0}
                        onClick={()=>setForm(current=>({...current,productIds:choices.map(product=>product.productId)}))}>Select all eligible products ({choices.length})</button>
                    <button type="button" className={secondary} disabled={!form.productIds.length}
                        onClick={()=>setForm(current=>({...current,productIds:[]}))}>Clear all selections</button>
                </div>
                <label className="block text-sm">Find a product
                    <input className={field} type="search" value={productSearch} onChange={event => setProductSearch(event.target.value)} />
                </label>
                {productSearch.trim() && <div className="mt-2 flex flex-wrap gap-2">
                    <button type="button" className={secondary} disabled={!visible.length || visible.every(product=>selectedIds.has(product.productId))} onClick={()=>setForm(current=>({...current,productIds:[...new Set([...current.productIds,...visible.map(product=>product.productId)])]}))}>Select matching products</button>
                    <button type="button" className={secondary} disabled={!visible.some(product=>selectedIds.has(product.productId))} onClick={()=>setForm(current=>({...current,productIds:current.productIds.filter(id=>!visible.some(product=>product.productId===id))}))}>Clear matching products</button>
                </div>}
                <div className="mt-2 grid max-h-48 gap-1 overflow-auto rounded-lg border bg-white p-2 sm:grid-cols-2">
                    {visible.length === 0 && <p className="p-2 text-sm text-stone-700">{choices.length === 0 ? "No active branch products are available." : "No products match your search."}</p>}
                    {visible.map(product => <label key={product.productId} className="flex min-h-11 items-center gap-2 rounded-lg px-2 text-sm">
                        <input type="checkbox" checked={selectedIds.has(product.productId)} onChange={event =>
                            setForm(current => ({...current, productIds: event.target.checked
                                ? [...new Set([...current.productIds, product.productId])] : current.productIds.filter(id => id !== product.productId)}))} />
                        <span className="min-w-0 break-words">{product.productName}</span>
                    </label>)}
                </div>
                {retired.length > 0 && <div className="mt-2 rounded-lg bg-amber-50 p-2 text-sm text-amber-950">
                    <p>{retired.length} selected products are no longer available at this branch.</p>
                    <button type="button" className="min-h-11 font-semibold underline" onClick={() =>
                        setForm(current => ({...current, productIds: current.productIds.filter(id => !retired.includes(id))}))}>Remove unavailable products</button>
                </div>}
                {form.productIds.length > maxZoneProducts && <p role="alert" className="text-sm text-red-900">A zone supports up to 5,000 products. Narrow your selection before saving.</p>}
            </fieldset>
            <label className="flex min-h-11 items-center gap-2 rounded-lg bg-white px-3 text-sm font-semibold"><input type="checkbox" disabled={busy} checked={form.active}
                onChange={event => setForm(current => ({...current, active: event.target.checked}))} />Enable this delivery zone</label>
            <label className="flex min-h-11 items-center gap-2 rounded-lg bg-white px-3 text-sm font-semibold"><input type="checkbox" disabled={busy} checked={!form.riderPaused}
                onChange={event => setForm(current => ({...current, riderPaused: !event.target.checked}))} />Allow rider dispatch</label>
            <p className="text-sm text-stone-700 sm:col-span-2">Enabling a zone does not guarantee checkout availability. Published coverage, active windows and eligible riders are checked separately.</p>
            <div className="flex flex-wrap gap-2 sm:col-span-2"><button type="submit" disabled={busy || conflict || (form.active && !form.riderPaused && form.productIds.length === 0) || retired.length > 0 || form.productIds.length > maxZoneProducts}
                className="min-h-11 rounded-lg bg-[#7a1625] px-4 font-semibold text-white disabled:opacity-50">{busy ? "Saving…" : "Save zone"}</button>
                <button type="button" className={secondary} disabled={busy} onClick={() => {if (!canLeave()) return;setFormOpen(false);setZoneId(undefined);setError("");setNotice("");}}>Close</button>
            </div>
        </form>}
        {formOpen && features?.deliveryCapacity === true && selectedZone && <button type="button" className={secondary} disabled={busy} onClick={()=>{if (!canLeave()) return;setScheduleZone(selectedZone);setFormOpen(false);}}>Open schedule & riders</button>}
        {scheduleZone && features?.deliveryCapacity === true && <div className="rounded-xl bg-stone-50 p-3">
            <div className="flex flex-wrap items-center justify-between gap-2"><h3 className="font-bold">Schedule · {scheduleZone.locality}</h3><button type="button" className={secondary} onClick={()=>{if (!canLeave()) return;setScheduleZone(undefined);setZoneId(undefined);}}>Close schedule</button></div>
            <DeliveryCapacitySettings key={scheduleZone.id} branchId={branchId} zoneId={scheduleZone.id} authorization={authorization} onUnsavedChange={setScheduleDirty}/>
        </div>}
    </section>;
}
