"use client";

import {useEffect, useState, type FormEvent} from "react";
import DeliveryMap, {type DeliveryPoint} from "@/components/location/DeliveryMap";
import {adminFetch} from "@/services/adminApi";

type Boundary = {vertices: {latitude: number; longitude: number}[]; reviewed: boolean};

export function DeliveryBoundarySettings({branchId, zoneId, authorization, center}:
        {branchId: number; zoneId: number; authorization: string; center?: DeliveryPoint}) {
    const [vertices, setVertices] = useState<DeliveryPoint[]>([]);
    const [mapOpen, setMapOpen] = useState(false);
    const [reviewed, setReviewed] = useState(false);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");
    const [notice, setNotice] = useState("");
    const path = `/api/admin/branches/${branchId}/delivery-zones/${zoneId}/boundary`;

    useEffect(() => {
        const controller = new AbortController();
        adminFetch(path, authorization, {signal: controller.signal}).then(async response => {
            if (response.status === 404) return;
            if (!response.ok) throw new Error("Boundary could not be loaded.");
            const boundary = await response.json() as Boundary;
            if (!controller.signal.aborted) {
                setVertices(boundary.vertices);
                setReviewed(boundary.reviewed);
            }
        }).catch(failure => {if (!controller.signal.aborted) setError(failure instanceof Error ? failure.message : "Boundary unavailable.");});
        return () => controller.abort();
    }, [path, authorization]);

    async function save(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();
        if (vertices.length < 3 || vertices.length > 100) {
            setError("Mark 3 to 100 points around the delivery area."); return;
        }
        setBusy(true); setError(""); setNotice("");
        try {
            const response = await adminFetch(path, authorization, {method: "PUT",
                headers: {"Content-Type": "application/json"},
                body: JSON.stringify({vertices, reviewed})});
            if (!response.ok) throw new Error("Boundary could not be saved. Check the coordinates, zone and crossing edges.");
            setNotice("Boundary saved. Only reviewed boundaries are used to check customer pins.");
        } catch (failure) {setError(failure instanceof Error ? failure.message : "Boundary could not be saved.");}
        finally {setBusy(false);}
    }

    return <section className="mt-6 rounded-xl border border-[#d8c9bd] p-4">
        <h3 className="font-bold">Reviewed address boundary</h3>
        <p className="mt-1 text-sm text-[#756763]">Tap the outer corners in order to outline where this branch delivers. Follow the streets on the map and review the shape before saving.</p>
        {error && <p role="alert" className="mt-2 text-red-800">{error}</p>}
        {notice && <p role="status" className="mt-2 text-[#17645b]">{notice}</p>}
        <form onSubmit={save} className="mt-4 grid gap-3">
            <button type="button" className="min-h-11 rounded-lg border px-4 font-semibold"
                onClick={() => setMapOpen(value => !value)}>{mapOpen ? "Close coverage map" : "Open coverage map"}</button>
            {mapOpen && <DeliveryMap boundary center={vertices[0] ?? center} points={vertices}
                onPick={point => {
                    if (busy || vertices.length >= 100) return;
                    setVertices(current => [...current, point]); setReviewed(false);
                }} />}
            <div className="flex items-center gap-3">
                <span>{vertices.length} points</span>
                <button type="button" disabled={busy || vertices.length === 0} className="min-h-11 font-semibold underline"
                    onClick={() => {setVertices(current => current.slice(0, -1)); setReviewed(false);}}>Undo last point</button>
            </div>
            <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={reviewed}
                onChange={event => setReviewed(event.target.checked)} />Coverage vertices reviewed for this branch</label>
            <button type="submit" disabled={busy} className="min-h-11 rounded-lg bg-[#7a1625] px-4 font-semibold text-white disabled:opacity-50">
                {busy ? "Saving..." : "Save boundary"}</button>
        </form>
    </section>;
}
