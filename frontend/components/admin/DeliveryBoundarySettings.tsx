"use client";

import {useEffect, useState} from "react";
import DeliveryMap, {type DeliveryPoint} from "@/components/location/DeliveryMap";
import {adminFetch} from "@/services/adminApi";

type Boundary = {vertices: DeliveryPoint[]; reviewed: boolean; revision?: string};

export function DeliveryBoundarySettings({branchId, zoneId, authorization, center, label}:
        {branchId: number; zoneId: number; authorization: string; center?: DeliveryPoint; label: string}) {
    const [published, setPublished] = useState<Boundary>();
    const [vertices, setVertices] = useState<DeliveryPoint[]>([]);
    const [step, setStep] = useState<"overview" | "draw" | "review">("overview");
    const [reload, setReload] = useState(0);
    const [busy, setBusy] = useState(false);
    const [conflict, setConflict] = useState(false);
    const [error, setError] = useState("");
    const [notice, setNotice] = useState("");
    const path = `/api/admin/branches/${branchId}/delivery-zones/${zoneId}/boundary`;
    const button = "min-h-11 rounded-xl border border-stone-300 bg-white px-4 font-semibold disabled:opacity-50";
    const primary = "min-h-11 rounded-xl bg-[#7a1625] px-4 font-semibold text-white disabled:opacity-50";

    useEffect(() => {
        const controller = new AbortController();
        adminFetch(path, authorization, {signal: controller.signal}).then(async response => {
            if (!response.ok && response.status !== 404) throw new Error("Coverage could not be loaded.");
            const boundary = response.ok ? await response.json() as Boundary
                : {vertices: [], reviewed: false, revision: "new"};
            if (!controller.signal.aborted) {
                setPublished(boundary);
                setVertices(boundary.vertices);
                setConflict(false);
            }
        }).catch(() => {if (!controller.signal.aborted) setError("Coverage could not be loaded. Try again.");});
        return () => controller.abort();
    }, [path, authorization, reload]);

    async function publish() {
        if (!published || conflict || step !== "review" || busy) return;
        setBusy(true); setError(""); setNotice("");
        try {
            const response = await adminFetch(path, authorization, {method: "PUT",
                headers: {"Content-Type": "application/json"},
                body: JSON.stringify({vertices, reviewed: true, revision: published.revision}),
            });
            if (response.status === 409) {
                setConflict(true);
                setError("Another supervisor updated this coverage. Reload it before publishing.");
                return;
            }
            if (!response.ok) throw new Error("Could not publish. Check for edges that cross or points outside the supported area.");
            const result = await response.json() as Boundary;
            setPublished(result);
            setVertices(result.vertices);
            setStep("overview");
            setNotice("Reviewed coverage published.");
        } catch (failure) {setError(failure instanceof Error ? failure.message : "Could not publish coverage.");}
        finally {setBusy(false);}
    }

    return <section className="mt-6 space-y-4 rounded-2xl border border-stone-200 bg-white p-4 sm:p-5">
        <div className="flex flex-wrap items-center justify-between gap-2">
            <div><h3 className="text-lg font-bold">Delivery coverage map</h3>
                <p className="text-sm text-stone-600">{label}</p></div>
            {published && <span className="rounded-full bg-stone-100 px-3 py-1 text-sm font-semibold">
                {published.reviewed ? "Published manual coverage" : "No reviewed coverage"}
            </span>}
        </div>
        {error && <p role="alert" className="text-red-800">{error}</p>}
        {notice && <p role="status" className="text-emerald-900">{notice}</p>}
        {(!published || conflict) && <button type="button" className={button}
            onClick={() => {setError("");setStep("overview");setReload(value => value + 1);}}>Reload coverage</button>}
        {published && step === "overview" && <button type="button" className={primary}
            onClick={() => {setVertices(published.vertices);setNotice("");setStep("draw");}}>Open coverage map</button>}
        {step !== "overview" && <>
            <h4 className="font-bold">{step === "draw" ? "Draw the delivery area" : "Review coverage before publishing"}</h4>
            <p className="text-sm text-stone-700">{step === "draw"
                ? "Tap along the streets at the edge of the area. Drag numbered points to adjust the outline."
                : "Check the filled area before publishing. The dashed outline, when shown, is the coverage already in use."}</p>
            <DeliveryMap key={step} boundary center={vertices[0] ?? center} points={vertices}
                previous={step === "review" && published?.reviewed ? published.vertices : undefined}
                onMovePoint={step === "draw" ? (index, point) => {
                    setVertices(current => current.map((value, i) => i === index ? point : value));
                } : undefined}
                readOnly={step === "review"}
                onPick={point => setVertices(current => current.length < 100 ? [...current, point] : current)} />
            <div className="flex flex-wrap items-center gap-3">
                {step === "draw" ? <>
                    <span className="mr-auto text-sm">{vertices.length} points</span>
                    <button type="button" disabled={!vertices.length} className={button}
                        onClick={() => setVertices(current => current.slice(0, -1))}>Undo point</button>
                    <button type="button" disabled={!vertices.length} className={button}
                        onClick={() => setVertices([])}>Clear draft</button>
                    <button type="button" disabled={vertices.length < 3 || conflict} className={primary}
                        onClick={() => {setError("");setStep("review");}}>Review coverage</button>
                </> : <>
                    <button type="button" disabled={busy} className={button} onClick={() => setStep("draw")}>Back to drawing</button>
                    <button type="button" disabled={busy || conflict} className={primary}
                        onClick={() => void publish()}>{busy ? "Publishing…" : "Publish coverage"}</button>
                </>}
                <button type="button" disabled={busy} className={button}
                    onClick={() => {setError("");setStep("overview");}}>Close map</button>
            </div>
        </>}
    </section>;
}
