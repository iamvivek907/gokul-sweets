"use client";

import {useEffect, useRef, useState} from "react";
import Link from "next/link";
import type {FeatureCollection} from "geojson";
import DeliveryMap, {type DeliveryPoint} from "@/components/location/DeliveryMap";
import {adminFetch} from "@/services/adminApi";
import {listEligibleDeliveryProducts, type EligibleDeliveryProduct} from "@/services/adminDeliveryZonesApi";

type Tier = {tier: number; enabled: boolean; fee: number; minimum: number; zone_id?: number | null};
type FixedFeeDraft = Record<number, {fee:string; minimum:string}>;
const validFee = (value: string) => /^\d+(?:\.\d{1,2})?$/.test(value) && Number(value) <= 100000;
type SettingsDraft = {baseline: string; values: Record<string, string>; submittedRevision?: number};
const tierBaseline = (item: Tier, publishedId?: string, pricingMode?: string, pricingRevision?: number) => JSON.stringify([publishedId, item.enabled, item.fee, item.minimum, pricingMode, pricingRevision]);
const rolloutBaseline = (status: Status) => JSON.stringify([status.published_id, status.mode, status.max_ride_mins, status.pricing_revision, status.operating_zone_id]);
const coverageLabels = {
    REVIEW_ONLY: "Road-based checkout in review mode",
    BRANCH_CLOSED: "Branch closed or inactive",
    PAUSED: "Delivery checkout paused",
    EXPIRED: "Published coverage expired",
    UNVERIFIED: "Published coverage needs verification",
    NO_ENABLED_TIERS: "No coverage tiers enabled",
    ACTIVE: "Road coverage active",
} as const;
type Status = {
    state?: string; draft_id?: string; published_id?: string; previous_id?: string;
    mode: "SHADOW" | "PILOT"; max_ride_mins: number; tiers: Tier[];
    operating_zone_id?: number | null; operating_zones?: {id: number; locality_key: string; postal_code: string}[];
    coverage_status?: keyof typeof coverageLabels; published_expires_at_ms?: number;
    live_route_status?: "NOT_CHECKED" | "BRANCH_ACCESS_OK" | "MERCHANT_ACCESS_FAILED" | "ROUTING_UNAVAILABLE"; live_route_checked_at_ms?: number;
    routing_configured?: boolean; routing_verified?: boolean; draft_has_verified_geometry?: boolean;
    pricing_mode?: "STRICT_COST" | "PUBLISHED_TIER"; pricing_ready?: boolean; pricing_revision?: number; strict_restore_ready?: boolean; cost_snapshot_status?: string; cost_status?: string; incompatible_pricing_tiers?: number[];
    checkout_enabled?: boolean; branch_accepting_orders?: boolean; active_zone_ready?: boolean; zone_unpaused_ready?: boolean; products_ready?: boolean; eligible_zone_ready?: boolean; boundary_required?: boolean; boundary_ready?: boolean; within_hours?: boolean; capacity_today?: boolean;
};

const tiers = ["Core · up to 10 min", "Extended · up to 20 min", "Outer · up to 30 min"];
const control = "min-h-11 rounded-lg border border-stone-300 bg-white px-3 font-semibold disabled:bg-stone-100 disabled:text-stone-700";
const primary = "min-h-11 rounded-lg bg-[#165548] px-4 font-semibold text-white disabled:bg-stone-200 disabled:text-stone-700";

export function RoadTopologyPanel({branchId, authorization, canReset, onUnsavedChange, zoneRevision = 0}: {branchId: number; authorization: string; canReset: boolean; onUnsavedChange?: (dirty: boolean) => void; zoneRevision?: number}) {
    const base = `/api/admin/branches/${branchId}/zones`;
    const [status, setStatus] = useState<Status>();
    const [features, setFeatures] = useState<FeatureCollection>();
    const [products, setProducts] = useState<EligibleDeliveryProduct[]>([]);
    const [points, setPoints] = useState<DeliveryPoint[]>([]);
    const [tier, setTier] = useState(1);
    const [drawing, setDrawing] = useState(false);
    const [drawingVersion, setDrawingVersion] = useState<string>();
    const [review, setReview] = useState("");
    const [reviewedVersion, setReviewedVersion] = useState<string>();
    const confirmationRef = useRef<HTMLDivElement>(null);
    const [pricingReview, setPricingReview] = useState<{mode: "STRICT_COST" | "PUBLISHED_TIER"; revision: number; tiers: Tier[]; replacements?: FixedFeeDraft}>();
    useEffect(() => { if (review) {
        confirmationRef.current?.focus({preventScroll:true});
        confirmationRef.current?.scrollIntoView({block:"nearest"});
    } }, [review]);
    const [revision, setRevision] = useState(0);
    const [loadedRevision, setLoadedRevision] = useState(-1);
    const [loadedZoneRevision, setLoadedZoneRevision] = useState(-1);
    const savingRef = useRef(false);
    const [drafts, setDrafts] = useState<Record<string, SettingsDraft>>({});
    const [productDirty, setProductDirty] = useState(false);
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");
    const [loadError, setLoadError] = useState("");
    const [mapError, setMapError] = useState("");
    const [feedback, setFeedback] = useState("");

    const hasDrafts = Object.keys(drafts).length > 0;
    useEffect(() => {
        onUnsavedChange?.((drawing && points.length > 0) || hasDrafts || productDirty || busy || !!pricingReview);
        return () => onUnsavedChange?.(false);
    }, [drawing, points.length, hasDrafts, productDirty, busy, pricingReview, onUnsavedChange]);

    useEffect(() => {
        const controller = new AbortController();
        let timer: number | undefined;

        // Schedule the next poll only after this request completes.
        async function loadStatus() {
            const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(10000)]);
            try {
                const response = await adminFetch(`${base}/generation`, authorization, {signal});
                if (controller.signal.aborted) return;
                if (response.status === 404) {
                    setStatus(undefined);
                    setFeatures(undefined);
                    setLoadError("");
                    setMapError("");
                    return;
                }
                if (!response.ok) throw new Error("Could not read automated coverage settings.");
                const current: Status = await response.json();
                if (controller.signal.aborted) return;
                setStatus(current);
                setDrafts(previous => Object.fromEntries(Object.entries(previous).filter(([key, draft]) => {
                    if (draft.submittedRevision === undefined || draft.submittedRevision > revision) return true;
                    if (key === "rollout") return current.mode !== draft.values.mode
                        || current.max_ride_mins !== Number(draft.values.rideMins)
                        || (current.operating_zone_id ?? 0) !== Number(draft.values.operatingZone);
                    const tier = current.tiers.find(item => String(item.tier) === key);
                    return !tier || String(tier.enabled) !== draft.values.enabled
                        || tier.fee !== Number(draft.values.fee) || tier.minimum !== Number(draft.values.minimum);
                })));
                setLoadedRevision(revision);
                setLoadedZoneRevision(zoneRevision);
                setFeedback(previous => current.state === "READY" && /queued/i.test(previous) ? "" : previous);
                setLoadError("");

                const generating = current.state === "RUNNING" || current.state === "QUEUED";
                const untilExpiry = current.coverage_status === "ACTIVE" && current.published_expires_at_ms
                    ? Math.max(1000, current.published_expires_at_ms - Date.now() + 250) : 30000;
                timer = window.setTimeout(loadStatus, generating ? 5000 : Math.min(30000, untilExpiry));
            } catch {
                if (controller.signal.aborted) return;
                setLoadError("Could not read automated coverage settings.");
                timer = window.setTimeout(loadStatus, 30000);
            }
        }

        void loadStatus();
        return () => {
            controller.abort();
            window.clearTimeout(timer);
        };
    }, [authorization, base, revision, zoneRevision]);

    const enabled = status !== undefined;
    const draftId = status?.draft_id;
    const publishedId = status?.published_id;
    const publishedExpiry = status?.published_expires_at_ms;
    useEffect(() => {
        if (!enabled) return;
        const controller = new AbortController();
        let timer: number | undefined;

        // The map includes neighboring branches, even when this branch's version is unchanged.
        async function loadMap() {
            const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(10000)]);
            try {
                const response = await adminFetch("/api/admin/topology/map", authorization, {signal});
                if (!response.ok) throw new Error("The coverage map could not load.");
                const shapes: FeatureCollection = await response.json();
                if (controller.signal.aborted) return;
                setFeatures(shapes);
                setMapError("");
                timer = window.setTimeout(loadMap, 30000);
            } catch {
                if (controller.signal.aborted) return;
                setMapError("The coverage map could not refresh. Retrying…");
                timer = window.setTimeout(loadMap, 10000);
            }
        }

        void loadMap();
        return () => {
            controller.abort();
            window.clearTimeout(timer);
        };
    }, [authorization, base, draftId, enabled, publishedExpiry, publishedId, revision]);

    useEffect(() => {
        const controller = new AbortController();
        if (enabled) void listEligibleDeliveryProducts(branchId, authorization, controller.signal)
            .then(result => {if (!controller.signal.aborted) setProducts(result);})
            .catch(() => {if (!controller.signal.aborted) setProducts([]);});
        return () => controller.abort();
    }, [authorization, branchId, enabled]);

    function editDraft(key: string, baseline: string, values: Record<string, string>) {
        setDrafts(previous => ({...previous, [key]: {baseline: previous[key]?.baseline ?? baseline, values}}));
    }
    function discardDraft(key: string) {
        setDrafts(previous => Object.fromEntries(Object.entries(previous).filter(([name]) => name !== key)));
    }
    async function save(path: string, method: string, message: string, body?: object, draftKey?: string) {
        if (savingRef.current || (drawing && !path.endsWith("/override"))) return;
        if ((path.endsWith("/status") || path.endsWith("/rollout") || path.endsWith("/pricing")) && ((loadedRevision !== revision || loadedZoneRevision !== zoneRevision) || loadError)) return;
        savingRef.current = true;
        setBusy(true);
        setError("");
        setFeedback("");
        try {
            const response = await adminFetch(path, authorization, {
                method, headers: {"Content-Type": "application/json"},
                body: body ? JSON.stringify(body) : undefined,
            });
            if (!response.ok) throw new Error(response.status === 409
                ? path.endsWith("/pricing") || path.endsWith("/status")
                    ? "Delivery settings changed or a prerequisite is unavailable. Refresh and review the latest settings."
                    : "Coverage changed or is unverified. Reload and review the latest map."
                : response.status === 403 ? "Your role cannot perform this change."
                : "Could not save this change. Check the settings and try again.");
            setReview("");
            setPricingReview(undefined);
            setDrawing(false);
            setDrawingVersion(undefined);
            setPoints([]);
            setFeedback(message);
            if (draftKey) setDrafts(previous => previous[draftKey]
                ? {...previous, [draftKey]: {...previous[draftKey], submittedRevision: revision + 1}} : previous);
            if (path.endsWith("/transit")) setProductDirty(false);
            setRevision(current => current + 1);
        } catch (failure) {
            setError(failure instanceof Error ? failure.message : "Could not save.");
        } finally {
            savingRef.current = false;
            setBusy(false);
        }
    }

    if (!status) return loadError ? <p role="alert">{loadError}</p> : null;

    const mapFeatures = features?.features ?? [];
    const branch = mapFeatures.find(item => item.properties?.kind === "branch" && item.properties.branchId === branchId);
    const center = branch?.geometry.type === "Point"
        ? {longitude: branch.geometry.coordinates[0], latitude: branch.geometry.coordinates[1]} : undefined;
    const active = mapFeatures.filter(item => item.properties?.kind === "tier"
        && item.properties.branchId === branchId && item.properties.published && item.properties.version === status.published_id);
    const draft = mapFeatures.filter(item => item.properties?.kind === "tier"
        && item.properties.branchId === branchId && item.properties.version === status.draft_id);
    const pairs = mapFeatures.filter(item => item.properties?.kind === "pair" && item.properties.paired && item.properties.branches?.includes(branchId));
    const currentDraftVisible = !!status.draft_id && status.state === "READY"
        && (loadedRevision === revision && loadedZoneRevision === zoneRevision) && !loadError && !mapError && !!center && draft.length > 0;
    const drawingStale = drawing && drawingVersion !== status.draft_id;
    const alreadyPublished = !!status.published_id && status.draft_id === status.published_id;
    const canPublish = !!status.draft_id && status.draft_id !== status.published_id
        && status.state === "READY" && (loadedRevision === revision && loadedZoneRevision === zoneRevision) && !loadError && !mapError && !!center
        && status.routing_configured === true && status.routing_verified === true && status.draft_has_verified_geometry === true
        && draft.some(item => item.properties?.source !== "FALLBACK_BUFFER");
    const blockedReason = (loadedRevision !== revision || loadedZoneRevision !== zoneRevision) ? "Refreshing coverage status…"
        : loadError || mapError ? "Refresh the coverage status and map before publishing."
        : !features ? "Loading the coverage map…"
        : !center ? "Set the branch location before reviewing coverage."
        : status.routing_configured !== true ? "The road routing service configuration is not confirmed."
        : status.routing_verified !== true ? "The road routing profile has not been verified."
        : !status.draft_id || status.state !== "READY" ? "Generate a current coverage draft first."
        : "No current verified road geometry is available. Check the routing service and regenerate.";
    const coverageStatus = loadError || (loadedRevision !== revision || loadedZoneRevision !== zoneRevision) ? undefined : status.coverage_status;
    const live = coverageStatus === "ACTIVE";
    const configured = status.mode === "PILOT";
    const displayed: FeatureCollection = {type: "FeatureCollection", features: mapFeatures.filter(item => item.properties?.kind !== "pair"
        || item.properties.paired).map(item => configured && !live && item.properties?.kind === "tier"
            && item.properties.branchId === branchId && item.properties.published
            ? {...item, properties: {...item.properties, unavailable: true}} : item)};
    const pick = (point: DeliveryPoint) => setPoints(current => current.length < 100 ? [...current, point] : current);

    const confirmation = review ? <div ref={confirmationRef} tabIndex={-1} role="group" aria-label="Confirm coverage change" className="space-y-2 rounded-xl bg-amber-50 p-4">
            <p>{review === "publish" ? "Publish these reviewed borders? New pilot quotes will use this version." : review === "rollback" ? "Restore the previous published borders?" : "Generate a new draft without manual borders? Published coverage stays in place until you review and publish."}</p>
            {review === "publish" && reviewedVersion !== status.draft_id && <p role="alert">Coverage changed. Cancel and review the latest draft.</p>}
            <div className="flex flex-wrap gap-2">
                <button className={control} onClick={() => setReview("")}>Cancel</button>
                <button className={primary} disabled={busy || drawing || hasDrafts || (review === "publish" && (!canPublish || reviewedVersion !== status.draft_id)) || (review === "rollback" && reviewedVersion !== status.published_id)} onClick={() => review === "reset"
                    ? void save(`${base}/regenerate?forceReset=true`, "POST", "Reset queued for the next draft.")
                    : void save(`${base}/publish`, "POST", "Coverage version updated.", {
                        expectedDraft: reviewedVersion, rollback: review === "rollback",
                    })}>{review === "publish" ? "Publish coverage" : review === "rollback" ? "Restore previous version" : "Generate reset draft"}</button>
            </div>
        </div> : null;
    const fresh = !loadError && (loadedRevision === revision && loadedZoneRevision === zoneRevision);
    const pricingChanged = pricingReview && (pricingReview.revision !== status.pricing_revision || JSON.stringify(pricingReview.tiers) !== JSON.stringify(status.tiers));
    const pricingBusy = !fresh || busy || drawing || hasDrafts || productDirty;
    const replacements = pricingReview?.replacements;
    const invalidFixedFees = !!replacements && Object.values(replacements).some(value=>!validFee(value.fee)||!validFee(value.minimum));
    const approvedPricing = status.pricing_mode === "PUBLISHED_TIER";
    const fixedPricing = approvedPricing && status.mode === "PILOT";
    const economicsDisabled = status.cost_status === "DISABLED";
    const legacyPricing = status.mode === "SHADOW" && economicsDisabled;
    const incompatiblePricingTiers = status.incompatible_pricing_tiers ?? [];
    const incompatiblePricingText = incompatiblePricingTiers.length > 0
        ? `Saved delivery fees exceed the strict fee cap for: ${incompatiblePricingTiers.map(t => tiers[t-1]).join(", ")}. Review those tier fees or the strict pricing policy.`
        : undefined;
    const readinessRows: [string, boolean | undefined, string][] = [
        ["Checkout feature",status.checkout_enabled,"Not enabled"],
        ["Branch accepting orders",status.branch_accepting_orders,"Branch closed or checkout paused"],
        ["Active delivery zone",status.active_zone_ready,"Enable a delivery zone"],
        ["Zone delivery enabled",status.zone_unpaused_ready,"All active zones paused"],
        ["Eligible products",status.products_ready,"No eligible products available"],
        ...(status.boundary_required === false ? [] : [["Delivery geography",status.boundary_ready,status.active_zone_ready === false ? "No active zone" : "Link published coverage or review a zone boundary"] as [string, boolean | undefined, string]]),
        ["Operating hours right now",status.within_hours,status.active_zone_ready === false ? "No active zone hours" : "Outside configured hours"],
        ["Eligible delivery zone & products",status.eligible_zone_ready,"No zone meets all requirements"],
        ["Upcoming capacity today",status.capacity_today,"No bookable windows"],
        ["Delivery pricing",status.pricing_ready,incompatiblePricingText ? "Tier fees exceed cap" : "Action required"],
    ];
    const currentRolloutBaseline = rolloutBaseline(status);
    const rolloutValues = drafts.rollout?.values ?? {mode: status.mode, rideMins: String(status.max_ride_mins), operatingZone: String(status.operating_zone_id ?? 0)};
    const rolloutConflict = !!drafts.rollout && drafts.rollout.baseline !== currentRolloutBaseline;
    const invalidOperatingZone = rolloutValues.operatingZone !== "0" && !status.operating_zones?.some(zone => zone.id === Number(rolloutValues.operatingZone));
    const rolloutDisabled = busy || drawing || (loadedRevision !== revision || loadedZoneRevision !== zoneRevision) || !!loadError;
    return <section className="space-y-5 rounded-2xl border border-stone-200 bg-white p-4 sm:p-6" aria-label="Automated coverage">
        <header>
            <h2 className="text-2xl font-bold text-stone-900">Road-aware coverage</h2>
            <p className="mt-1 text-sm text-stone-700">Manage the area your riders can reach.</p>
        </header>
        {loadError && <p role="alert" className="rounded-lg bg-rose-50 p-3 text-rose-900">{loadError}</p>}
        {error && <p role="alert" className="rounded-lg bg-rose-50 p-3 text-rose-900">{error}</p>}
        {feedback && <p role="status" className="rounded-lg bg-emerald-50 p-3">{feedback}</p>}
        <div className="flex flex-wrap items-center gap-2">
            <button className={primary} disabled={busy || drawing || hasDrafts} onClick={() => void save(`${base}/regenerate`, "POST", "Generation queued.")}>Generate road zones</button>
            <button className={control} disabled={busy} onClick={() => setRevision(current => current + 1)}>Refresh</button>
            <span role="status" className="text-sm text-stone-700">{status.state === "READY" ? alreadyPublished ? "Current version published" : status.draft_has_verified_geometry === false ? "Draft generated · road routes unavailable" : "Draft ready to review"
                : status.state === "RUNNING" ? "Building road zones…" : status.state === "QUEUED" ? "Waiting for generation…" : "No generation running"}</span>
        </div>
        <nav aria-label="Delivery configuration shortcuts" className="flex flex-wrap gap-2">
            {status.published_id && <a href="#coverage-pricing" className={`${control} inline-flex items-center text-stone-900`}>Set delivery fees</a>}
            <a href="#delivery-zones" className={`${control} inline-flex items-center text-stone-900`}>Set delivery menu &amp; hours</a>
        </nav>
        <div className="min-w-0 space-y-3" aria-label="Coverage readiness">
            {status.published_id && <div role="status" className={`rounded-xl border p-4 ${live ? "border-emerald-200 bg-emerald-50 text-emerald-950" : "border-amber-200 bg-amber-50 text-amber-950"}`}>
                <h3 className="text-lg font-bold">{live ? "Coverage published" : coverageStatus ? coverageLabels[coverageStatus] : "Coverage status unavailable"}</h3>
                <p className="mt-1 text-sm">{live ? "Your road coverage is active." : coverageStatus === "REVIEW_ONLY"
                    ? "Published road coverage is in review mode. Existing locality-based delivery may still be available."
                    : coverageStatus === "EXPIRED" || coverageStatus === "UNVERIFIED"
                        ? "Review or regenerate verified road coverage before accepting delivery orders."
                        : coverageStatus === "NO_ENABLED_TIERS" ? "Enable a published coverage tier below."
                            : coverageStatus === "PAUSED" || coverageStatus === "BRANCH_CLOSED"
                                ? "Published coverage is saved; review branch operations before reopening delivery."
                                : "Refresh to check the current coverage status."}</p>
            </div>}
            {(!alreadyPublished || review === "publish") && <div className="space-y-3 rounded-xl border border-stone-200 bg-stone-50 p-4 text-stone-900">
                <h3 className="font-bold">{status.published_id ? canPublish ? "New coverage draft ready" : "New coverage draft not ready" : canPublish ? "Coverage is ready for review" : "Coverage is not ready"}</h3>
                {!canPublish && <p role="status" className="text-sm text-amber-950">{blockedReason}</p>}
                {!alreadyPublished && <button type="button" className={`${primary} w-full whitespace-normal`} disabled={busy || drawing || hasDrafts || !canPublish} onClick={()=>{setReviewedVersion(status.draft_id);setReview("publish");}}>Review &amp; publish coverage</button>}
                {review === "publish" && confirmation}
            </div>}
            <div className="space-y-3 rounded-xl border border-stone-200 bg-white p-4 text-stone-900" aria-label="Delivery readiness">
                <h3 className="font-bold">Delivery readiness</h3>
                {fresh && status.mode === "PILOT" && status.coverage_status === "ACTIVE" && status.published_id && <div role="status" className={`rounded-lg border p-3 text-sm ${status.live_route_status === "BRANCH_ACCESS_OK" ? "border-emerald-200 bg-emerald-50 text-emerald-950" : "border-amber-200 bg-amber-50 text-amber-950"}`}>
                    <p className="font-semibold">{status.live_route_status === "MERCHANT_ACCESS_FAILED" ? "Shop entrance needs attention" : status.live_route_status === "ROUTING_UNAVAILABLE" ? "Latest route check could not be completed" : status.live_route_status === "BRANCH_ACCESS_OK" ? "Latest branch access check passed" : "No recent live route check"}</p>
                    {status.live_route_status === "MERCHANT_ACCESS_FAILED" && <p>Confirm the actual rider entrance in <Link className="font-semibold underline" href="/admin/branches">Branches</Link>, then review the regenerated coverage.</p>}
                    {status.live_route_status === "ROUTING_UNAVAILABLE" && <p>Retry the delivery location check. If this persists, check the routing service and branch entrance.</p>}
                    {status.live_route_checked_at_ms && <p>Last checked: {new Date(status.live_route_checked_at_ms).toLocaleString("en-IN", {timeZone:"Asia/Kolkata"})} IST</p>}
                </div>}
                {!status.published_id && <p className="text-sm font-semibold text-amber-950">Publish verified coverage before enabling road-based checkout.</p>}
                <p className="text-sm text-stone-700">Coverage alone does not confirm that customers can order. Checkout also checks opening hours, eligible items, pricing and rider capacity for the selected address and time.</p>
                <dl className="space-y-2 text-sm">{readinessRows.map(([label,value,problem])=><div key={label} className="flex flex-wrap items-center justify-between gap-2 border-b border-stone-100 pb-2">
                    <dt>{label}</dt><dd className={`rounded-md px-2 py-1 font-semibold ${fresh && value===true ? "bg-emerald-50 text-emerald-950" : "bg-amber-50 text-amber-950"}`}>
                        {!fresh || value===undefined ? "Not confirmed" : value ? "Ready" : problem}</dd>
                </div>)}</dl>
                {fresh && status.published_id && status.boundary_required && status.boundary_ready === false && <p role="status" className="rounded-lg border border-amber-200 bg-amber-50 p-3 text-sm text-amber-950">Road coverage is published. Link an active operating zone below to use the verified road area for delivery without drawing a second boundary.</p>}
                {fresh && incompatiblePricingText && <p role="status" className="rounded-lg bg-amber-50 p-3 text-sm text-amber-950">{incompatiblePricingText}</p>}
                <div className="flex flex-wrap gap-2">
                    <a href="#delivery-zones" className={`${control} inline-flex items-center text-stone-900`}>Zones, products &amp; schedules</a>
                    {fresh && status.boundary_required && status.boundary_ready === false && status.active_zone_ready !== false && <a href="#delivery-zones" className={`${control} inline-flex items-center text-stone-900`}>Review zone coverage map</a>}
                    {status.published_id && <a href="#coverage-pricing" className={`${control} inline-flex items-center text-stone-900`}>Delivery pricing</a>}
                    {status.published_id && <a href="#coverage-checkout-mode" className={`${control} inline-flex items-center text-stone-900`}>Checkout settings</a>}
                    <Link href="/admin/delivery-dispatch" className={`${control} inline-flex items-center text-stone-900`}>Delivery dispatch</Link>
                </div>
            </div>
            <details key={String(alreadyPublished)} className="rounded-xl border border-stone-200 bg-white p-3 text-stone-900">
                <summary className="min-h-11 cursor-pointer content-center font-semibold">Advanced routing diagnostics</summary>
                <div className="space-y-2 pt-2 text-sm text-stone-800">
                    {!fresh && <p role="status">Last known details; refresh required.</p>}
                    <p>Branch location: {center ? "Available" : "Required"}</p>
                    <p>PostGIS spatial schema: Ready</p>
                    <p>Routing service: {status.routing_configured === undefined ? "Unknown" : status.routing_configured ? "Configured" : "Missing"}</p>
                    <p>Routing profile: {status.routing_verified === true ? "Verified" : status.routing_verified === false ? "Not verified" : "Unknown"}</p>
                    <p>Draft road geometry: {status.draft_has_verified_geometry === true ? "Verified geometry available" : status.draft_has_verified_geometry === false ? "No verified geometry" : "Unknown"}</p>
                    {status.routing_configured !== true || status.routing_verified !== true || status.draft_has_verified_geometry !== true ? <>
                        <p>{status.routing_configured !== true ? "Check the road routing service configuration." : status.routing_verified !== true
                            ? "Verify measured two-wheeler routes before enabling live coverage."
                            : "Check the routing service, dataset and branch pin, then regenerate."} Unverified estimates cannot enable delivery.</p>
                        <ul className="list-disc space-y-1 pl-5 [overflow-wrap:anywhere]"><li>GOKUL_DELIVERY_VALHALLA_URL</li><li>GOKUL_DELIVERY_VALHALLA_DATASET</li><li>GOKUL_DELIVERY_VALHALLA_PROFILE_VERIFIED</li></ul>
                    </> : <p className="font-medium text-emerald-900">Routing verification is complete.</p>}
                </div>
            </details>
        </div>
        {center ? <DeliveryMap key={String(drawing)} center={center} boundary={drawing} points={points} features={displayed}
            readOnly={!drawing || busy} onPick={pick} onMovePoint={busy ? undefined : (index, point) => setPoints(current => current.map((p, i) => i === index ? point : p))} />
            : mapError ? <p role="alert">{mapError}</p>
                : <p>{features ? "Set the branch pin to centre the coverage map." : "Loading coverage map…"}</p>}
        {center && mapError && <p role="alert">{mapError}</p>}
        <div aria-label="Map legend" className="grid grid-cols-2 gap-2 text-sm text-stone-800 sm:grid-cols-3">
            {[[ "bg-emerald-700","Published"],["bg-stone-500","Unavailable"],["bg-blue-700","Draft"],["bg-purple-700","Shared coverage"],["bg-amber-600","Unverified estimate"]].map(([color,label])=><span key={label} className="flex items-center gap-2"><span aria-hidden="true" className={`h-3 w-3 shrink-0 rounded-sm ${color}`}/>{label}</span>)}
        </div>
        {pairs.length > 0 && <details className="rounded-lg border p-3">
            <summary className="cursor-pointer font-semibold">Paired branches</summary>
            <ul className="mt-2 space-y-2 text-sm">{pairs.map(({properties}) => {
                const other = properties?.branches.find((id: number) => id !== branchId);
                const name = mapFeatures.find(item => item.properties?.kind === "branch" &&
                    item.properties.branchId === other)?.properties?.name;
                return <li key={other}><strong>{name}</strong> · {(properties?.straightMetres / 1000).toFixed(1)} km straight line
                    {properties?.roadMetres == null ? " · Road time unverified"
                        : ` · ${(properties.roadMetres / 1000).toFixed(1)} km by road · ${Math.ceil(properties.rideSeconds / 60)} min`}</li>;
            })}</ul>
        </details>}
        {draft.length > 0 && <ul className="grid gap-2 text-sm sm:grid-cols-3">
            {draft.map(item => <li key={item.properties?.zoneId} className="rounded-lg bg-stone-100 p-3">
                <strong className="block">{tiers[(item.properties?.tier ?? 1) - 1]}</strong>
                {item.properties?.source === "FALLBACK_BUFFER" ? "Unverified estimate" : item.properties?.source === "MANUAL_OVERRIDE" ? "Manual border" : "Routed by two-wheeler"}
                <span className="block text-stone-600">{item.properties?.published ? "Published" : "Draft"}</span>
                {item.properties?.expiresAt && <span className="block text-stone-600">Expires {new Intl.DateTimeFormat("en-IN",
                    {dateStyle: "medium", timeStyle: "short", timeZone: "Asia/Kolkata"}).format(new Date(item.properties.expiresAt))} IST</span>}
            </li>)}
        </ul>}
        {status.draft_id && center && <div className="flex flex-wrap gap-2">
            {!drawing && <button className={control} disabled={busy || hasDrafts || !!review || !currentDraftVisible} onClick={() => {setDrawingVersion(status.draft_id);setDrawing(true);}}>Draw a manual border</button>}
            {canReset && <button className={control} disabled={busy || drawing || hasDrafts} onClick={() => setReview("reset")}>Reset manual borders</button>}
            {status.previous_id && <button className={control} disabled={busy || drawing || hasDrafts} onClick={() => {setReviewedVersion(status.published_id);setReview("rollback");}}>Review rollback</button>}
        </div>}
        {review && review !== "publish" && confirmation}
        {drawing && <div className="space-y-3 rounded-xl bg-stone-50 p-4">
            <label className="block">Tier <select className={control} disabled={busy} value={tier} onChange={event => setTier(Number(event.target.value))}>
                {tiers.map((name, index) => <option key={name} value={index + 1}>{name}</option>)}</select></label>
            <p>Tap around the area in order. Drag a dot to adjust the border. Save or cancel your drawing before changing other coverage settings.</p>
            {drawingStale && <p role="alert" className="text-sm text-rose-900">Coverage changed while you were drawing. Cancel and review the new draft before editing again.</p>}
            <div className="flex flex-wrap gap-2">
                <button className={control} disabled={busy || !points.length} onClick={() => setPoints(current => current.slice(0, -1))}>Undo point</button>
                <button className={control} disabled={busy} onClick={() => {setDrawing(false); setDrawingVersion(undefined); setPoints([]);}}>Cancel</button>
                <button className={primary} disabled={busy || drawingStale || !currentDraftVisible || points.length < 3} onClick={() => void save(`${base}/${tier}/override`, "PUT",
                    "Manual border saved to a new draft.", {expectedDraft: drawingVersion, geometry: {type: "Polygon",
                        coordinates: [[...points, points[0]].map(point => [point.longitude, point.latitude])]}})}>Save draft border</button>
            </div>
        </div>}
        {hasDrafts && <button type="button" className={control} disabled={busy || (loadedRevision !== revision || loadedZoneRevision !== zoneRevision)} onClick={() => setDrafts({})}>Discard all unsaved coverage settings</button>}
        {status.published_id && <section id="coverage-pricing" className="scroll-mt-28 space-y-3 rounded-xl border border-stone-200 p-4 text-stone-900" aria-label="Delivery pricing policy">
            <h3 className="text-lg font-bold">Delivery fees & minimum orders</h3>
            <p className="text-sm text-stone-700">Set charges for each published road tier below. The approved tier pricing mode charges the entered delivery fee; strict cost mode treats it as a minimum fee.</p>
            <p className="text-sm">{!fresh ? "Refreshing pricing settings…" : fixedPricing ? "Published tier fees and minimums are used at checkout." : legacyPricing ? "Existing locality-based pricing is used at checkout." : "Strict cost policy is used at checkout."}</p>
            {fresh && status.pricing_ready === false && <p role="alert" className="rounded-lg bg-amber-50 p-3 text-amber-950">{economicsDisabled ? "Delivery pricing is not ready. Enable the delivery economics feature before using road-based checkout." : incompatiblePricingText ?? "Delivery pricing is not ready. The owner can approve the saved tier prices or restore valid cost inputs."}</p>}
            {fixedPricing && status.cost_snapshot_status !== "READY" && <p className="text-sm text-stone-700">Cost estimates are unavailable; contribution reporting will exclude orders without a verified cost snapshot.</p>}
            {canReset && status.pricing_mode && <>
                {!pricingReview && <div className="flex flex-wrap gap-2">
                    {!fixedPricing && status.mode === "PILOT" && <button type="button" className={primary} disabled={pricingBusy || economicsDisabled || status.pricing_revision === undefined} onClick={()=>setPricingReview({mode:"PUBLISHED_TIER",revision:status.pricing_revision!,tiers:status.tiers.map(t=>({...t})), replacements:Object.fromEntries(status.tiers.map(t=>[t.tier,{fee:String(t.fee),minimum:String(t.minimum)}]))})}>Review saved tier prices</button>}
                    {status.pricing_mode === "PUBLISHED_TIER" && <button type="button" className={control} disabled={pricingBusy || status.strict_restore_ready !== true || status.pricing_revision === undefined} onClick={()=>setPricingReview({mode:"STRICT_COST",revision:status.pricing_revision!,tiers:status.tiers.map(t=>({...t}))})}>Restore strict cost pricing</button>}
                </div>}
                {status.pricing_mode === "PUBLISHED_TIER" && status.strict_restore_ready !== true && <p className="text-sm text-stone-700">{status.cost_status === "IMPOSSIBLE_COST_POLICY" ? "Strict pricing cannot be restored: even the maximum delivery fee cannot cover the configured costs and minimum contribution. Review the cost inputs or keep approved tier pricing." : "Strict pricing cannot be restored until cost inputs are valid and every enabled published tier fits the strict fee cap."}</p>}
                {pricingReview && <div className="space-y-3 rounded-lg border border-amber-200 bg-amber-50 p-3" role="group" aria-label={pricingReview.mode === "STRICT_COST" ? "Confirm strict pricing" : "Approve tier prices"}>
                    {pricingReview.mode === "PUBLISHED_TIER" ? <>
                    <p className="text-sm font-semibold">Review or change the fixed fees and minimum orders. ₹0 means free delivery or no minimum. Approval saves the amounts and pricing mode together.</p>
                    <ul className="space-y-2 text-sm">{pricingReview.tiers.map(t=><li key={t.tier}>{tiers[t.tier-1]} · {`Fee ₹${t.fee} · Minimum ₹${t.minimum}`}{!t.enabled && " · Disabled"}</li>)}</ul>
                    {replacements && <fieldset disabled={pricingBusy || !!pricingChanged} className="grid gap-3">
                        <legend className="font-semibold">New fixed delivery fees</legend>
                        {pricingReview.tiers.map(t=><div key={t.tier} className="grid gap-2 rounded-lg border border-amber-200 bg-white p-3 sm:grid-cols-2">
                            <strong className="sm:col-span-2 text-sm">{tiers[t.tier-1]}</strong>
                            <label className="min-w-0 text-sm">Fixed delivery fee ₹<input aria-label={`Fixed delivery fee for ${tiers[t.tier-1]}`} className={`mt-1 block w-full ${control}`} type="number" min="0" max="100000" step="0.01" value={replacements[t.tier].fee}
                                onChange={e=>setPricingReview(current=>current?.replacements?{...current,replacements:{...current.replacements,[t.tier]:{...current.replacements[t.tier],fee:e.target.value}}}:current)}/></label>
                            <label className="min-w-0 text-sm">Minimum order ₹<input aria-label={`Minimum order for ${tiers[t.tier-1]}`} className={`mt-1 block w-full ${control}`} type="number" min="0" max="100000" step="0.01" value={replacements[t.tier].minimum}
                                onChange={e=>setPricingReview(current=>current?.replacements?{...current,replacements:{...current.replacements,[t.tier]:{...current.replacements[t.tier],minimum:e.target.value}}}:current)}/></label>
                        </div>)}
                        {invalidFixedFees && <p role="alert" className="text-sm text-red-900">Enter a valid fee and minimum for each tier (₹0–₹100,000, up to two decimal places).</p>}
                    </fieldset>}
                    <p className="text-sm">The approved prices replace the strict profitability gate for road-based checkout. Actual profitability may vary.</p></> : <p className="text-sm font-semibold">Restore strict cost pricing? Future delivery orders will be checked against the strict fee and contribution limits. Existing orders are unchanged.</p>}
                    {pricingChanged && <p role="alert">Pricing settings changed. Cancel and review again.</p>}
                    <div className="flex flex-wrap gap-2"><button className={control} type="button" disabled={busy} onClick={()=>setPricingReview(undefined)}>Cancel review</button>
                        <button className={primary} type="button" disabled={pricingBusy || !!pricingChanged || invalidFixedFees || (pricingReview.mode === "STRICT_COST" ? status.strict_restore_ready !== true : economicsDisabled || status.mode !== "PILOT" || pricingReview.tiers.length!==3)} onClick={()=>void save(`${base}/pricing`,"PUT",pricingReview.mode === "STRICT_COST" ? "Strict pricing restored." : "Published tier pricing enabled.",{mode:pricingReview.mode,tiers:pricingReview.tiers.map(({tier,enabled,fee,minimum})=>({tier,enabled,fee,minimum})),expectedRevision:pricingReview.revision,...(replacements && pricingReview.tiers.some(t=>Number(replacements[t.tier].fee)!==t.fee || Number(replacements[t.tier].minimum)!==t.minimum) ? {replacementTiers:pricingReview.tiers.map(t=>({tier:t.tier,enabled:t.enabled,fee:Number(replacements[t.tier].fee),minimum:Number(replacements[t.tier].minimum)}))} : {})})}>{pricingReview.mode === "STRICT_COST" ? "Confirm strict pricing" : "Approve tier pricing"}</button></div>
                </div>}
            </>}
            {!canReset && !economicsDisabled && status.pricing_ready === false && <p className="text-sm">Ask the owner to review delivery pricing.</p>}
        {status.tiers.some(item => item.zone_id != null || active.some(feature => feature.properties?.tier === item.tier)) && <div className="space-y-2">
            <h3 className="text-lg font-semibold">Published tier settings</h3>
            {approvedPricing && !canReset && <p className="text-sm text-stone-700">Only the owner can change approved fees and minimums. You can still open or pause tiers.</p>}
            {status.tiers.map(item => {
                const zone = active.find(feature => feature.properties?.tier === item.tier);
                const zoneId = item.zone_id ?? zone?.properties?.zoneId;
                if (zoneId == null) return null;
                const key = String(item.tier);
                const baseline = tierBaseline(item, status.published_id, status.pricing_mode, status.pricing_revision);
                const initial = {enabled: String(item.enabled), fee: String(item.fee), minimum: String(item.minimum)};
                const values = drafts[key]?.values ?? initial;
                const conflict = !!drafts[key] && drafts[key].baseline !== baseline;
                const disabled = busy || drawing || !!pricingReview || (loadedRevision !== revision || loadedZoneRevision !== zoneRevision) || !!loadError || !status.published_id || status.pricing_revision === undefined || !status.pricing_mode;
                return <form key={key} className="flex flex-wrap items-end gap-2 rounded-lg border p-3"
                    onSubmit={event => {event.preventDefault(); if (conflict || disabled) return;
                        void save(`/api/admin/zones/${zoneId}/status`, "PATCH", "Tier settings saved.", {
                            enabled: values.enabled === "true", fee: Number(values.fee), minimum: Number(values.minimum),
                            expected: {enabled:item.enabled, fee:item.fee, minimum:item.minimum, pricingMode:status.pricing_mode, publishedVersion:status.published_id, pricingRevision:status.pricing_revision},
                        }, key);}}>
                    <strong className="w-full">{tiers[item.tier - 1]}</strong>
                    <label className="flex min-h-11 items-center gap-2"><input name="enabled" type="checkbox" disabled={disabled} checked={values.enabled === "true"} onChange={e => editDraft(key, baseline, {...values, enabled: String(e.target.checked)})} /> Open</label>
                    <label className="text-sm">{approvedPricing ? "Delivery fee ₹" : "Fee floor ₹"}<input className={`block w-24 ${control}`} type="number" name="fee" min="0" max="100000" step="0.01" disabled={disabled || approvedPricing && !canReset} value={values.fee} onChange={e => editDraft(key, baseline, {...values, fee: e.target.value})} required /></label>
                    <label className="text-sm">Minimum ₹<input className={`block w-24 ${control}`} type="number" name="minimum" min="0" max="100000" step="0.01" disabled={disabled || approvedPricing && !canReset} value={values.minimum} onChange={e => editDraft(key, baseline, {...values, minimum: e.target.value})} required /></label>
                    {conflict && <p role="alert" className="w-full text-sm text-rose-900">Published settings changed. Discard this draft and review the latest values before saving.</p>}
                    {drafts[key] && <button type="button" className={control} disabled={disabled} onClick={() => discardDraft(key)}>Discard tier changes</button>}
                    <button className={control} disabled={disabled || conflict}>Save tier</button>
                </form>;
            })}
        </div>}
        </section>}
        {status.published_id && <form id="coverage-checkout-mode" className="flex scroll-mt-28 flex-wrap items-end gap-3"
                onSubmit={event => {event.preventDefault(); if (rolloutDisabled || rolloutConflict || invalidOperatingZone) return;
                    void save(`${base}/rollout`, "PUT", "Checkout rollout saved.", {
                        pilot: rolloutValues.mode === "PILOT", rideMins: Number(rolloutValues.rideMins),
                        expectedRevision: status.pricing_revision, expectedPublished: status.published_id,
                        operatingZoneId: Number(rolloutValues.operatingZone),
                    }, "rollout");}}>
                <label className="text-sm">Checkout mode<select name="mode" className={`block ${control}`} disabled={rolloutDisabled} value={rolloutValues.mode} onChange={e => editDraft("rollout", currentRolloutBaseline, {...rolloutValues, mode: e.target.value})}>
                    <option value="SHADOW">Review only</option><option value="PILOT">Live branch pilot</option></select></label>
                <label className="text-sm">Maximum ride (minutes)<input name="rideMins" className={`block w-24 ${control}`}
                    type="number" min="1" max="30" disabled={rolloutDisabled} value={rolloutValues.rideMins} onChange={e => editDraft("rollout", currentRolloutBaseline, {...rolloutValues, rideMins: e.target.value})} required /></label>
                <div className="w-full min-w-0 space-y-2">
                    <label className="block text-sm font-semibold">Delivery geography and operating zone
                        <select name="operatingZone" className={`mt-1 block w-full max-w-full ${control}`}
                            value={rolloutValues.operatingZone} disabled={rolloutDisabled}
                            onChange={e => editDraft("rollout", currentRolloutBaseline, {...rolloutValues, operatingZone: e.target.value})}>
                            <option value="0">Keep separately reviewed boundaries</option>
                            {invalidOperatingZone && <option value={rolloutValues.operatingZone}>Selected zone (unavailable)</option>}
                            {status.operating_zones?.map(zone => <option key={zone.id} value={zone.id}>Use published coverage · {zone.locality_key} · {zone.postal_code}</option>)}
                        </select>
                    </label>
                    <p className="text-sm text-stone-700">The selected zone supplies products, hours and rider schedules for the entire verified road area. No manual boundary is needed. This does not open delivery outside verified coverage.</p>
                    {rolloutValues.operatingZone !== "0" && rolloutValues.mode === "SHADOW" && <p className="text-sm text-stone-700">The linked zone will apply when live checkout is enabled.</p>}
                </div>
                {invalidOperatingZone && <p role="alert" className="w-full text-sm text-rose-900">The selected operating zone is no longer available. Choose another zone.</p>}
                {rolloutConflict && <p role="alert" className="w-full text-sm text-rose-900">Checkout settings changed. Discard this draft and review the latest values.</p>}
                {drafts.rollout && <button type="button" className={control} disabled={rolloutDisabled} onClick={() => discardDraft("rollout")}>Discard checkout changes</button>}
                <button className={control} disabled={rolloutDisabled || rolloutConflict || invalidOperatingZone}>Save checkout mode</button>
            </form>}
        {products.length > 0 && <details className="rounded-lg border p-3">
            <summary className="cursor-pointer font-semibold">Product travel limits</summary>
            <form className="mt-3 flex flex-wrap items-end gap-2" onChange={() => setProductDirty(true)} onSubmit={event => {
                event.preventDefault(); const form = new FormData(event.currentTarget);
                void save(`${base}/products/${Number(form.get("product"))}/transit`, "PUT", "Product travel limit saved.", {minutes: Number(form.get("minutes"))});
            }}>
                <label className="min-w-0 text-sm">Product<select name="product" disabled={busy} className={`block max-w-full ${control}`}>
                    {products.map(item => <option key={item.productId} value={item.productId}>{item.productName}</option>)}</select></label>
                <label className="text-sm">Ride limit (minutes)<input name="minutes" className={`block w-24 ${control}`}
                    type="number" min="1" max="30" disabled={busy} defaultValue="15" required /></label>
                <button className={control} disabled={busy || drawing}>Save limit</button>
                {productDirty && <button type="reset" className={control} disabled={busy} onClick={() => setProductDirty(false)}>Discard travel limit changes</button>}
            </form>
        </details>}

    </section>;
}
