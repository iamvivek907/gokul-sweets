"use client";

import Link from "next/link";
import {useEffect, useState} from "react";
import RiderDeviceRoster from "@/components/admin/RiderDeviceRoster";
import {RoadTopologyPanel} from "@/components/admin/RoadTopologyPanel";
import {DeliveryZonesSettings} from "@/components/admin/DeliveryZonesSettings";
import {useAdminAuth} from "@/contexts/AdminAuthContext";
import {useAdminBranchOptions} from "@/hooks/useAdminBranchOptions";
import {preferredAdminBranchId, rememberAdminBranchId} from "@/lib/adminBranchSelection";

export default function DeliverySetupPage() {
    const {profile, authorization, ready, hasPermission} = useAdminAuth();
    const {branches, error, retry} = useAdminBranchOptions(profile, authorization);
    const [branchId, setBranchId] = useState<number | null>(null);
    const [section, setSection] = useState<"zones" | "riders">("riders");
    const [unsaved, setUnsaved] = useState(false);
    const [roadUnsaved, setRoadUnsaved] = useState(false);
    const [zoneRevision, setZoneRevision] = useState(0);
    const dirty = unsaved || roadUnsaved;
    const canLeave = () => !dirty || window.confirm("Leave delivery setup? Unsaved coverage, zone or schedule changes may be lost.");
    useEffect(() => {
        if (!dirty) return;
        const beforeUnload = (event: BeforeUnloadEvent) => {
            event.preventDefault();
            event.returnValue = "";
        };
        const guardLink = (event: MouseEvent) => {
            if (event.button !== 0 || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) return;
            const link = event.target instanceof Element ? event.target.closest<HTMLAnchorElement>("a[href]") : null;
            if (!link || link.target && link.target !== "_self" || link.hasAttribute("download")) return;
            const destination = new URL(link.href);
            if (destination.origin !== window.location.origin || destination.pathname === window.location.pathname) return;
            if (!window.confirm("Leave delivery setup? Unsaved coverage, zone or schedule changes may be lost.")) {
                event.preventDefault();
                event.stopPropagation();
            }
        };
        window.addEventListener("beforeunload", beforeUnload);
        document.addEventListener("click", guardLink, true);
        return () => {
            window.removeEventListener("beforeunload", beforeUnload);
            document.removeEventListener("click", guardLink, true);
        };
    }, [dirty]);
    if (!ready) return <p role="status">Loading branch access…</p>;
    if (!profile || !authorization || !hasPermission("ORDER_VIEW")) return <p>Branch setup access is unavailable.</p>;
    const canManage = hasPermission("BRANCH_MANAGE");
    const branch = preferredAdminBranchId(profile.staffId, branches, branchId);
    return <main className="mx-auto max-w-3xl space-y-5 px-4 py-6">
        <Link href="/admin/delivery-dispatch" className="inline-flex min-h-11 items-center font-semibold underline">Back to Delivery dispatch</Link>
        <header><h1 className="text-2xl font-bold">Delivery setup</h1><p className="mt-1 text-sm text-stone-700">Set up each branch once. Use live dispatch for daily work and exceptions.</p></header>
        <label className="block font-semibold"><span id="delivery-setup-branch-label">Branch</span>
            <select aria-labelledby="delivery-setup-branch-label" className="mt-1 block min-h-11 w-full max-w-md rounded-lg border bg-white px-3"
                value={branch ?? ""} onChange={event => {
                    if (!canLeave()) return;
                    const next = Number(event.target.value);
                    setUnsaved(false); setRoadUnsaved(false); setBranchId(next); rememberAdminBranchId(profile.staffId, next);
                }}>
                {branches.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
            </select>
        </label>
        {error && <p role="alert">{error} <button type="button" onClick={retry}>Retry</button></p>}
        {branch && <div className={`grid gap-2 ${canManage?"grid-cols-2":"grid-cols-1"}`} aria-label="Setup sections">
            <button type="button" aria-pressed={section === "riders"} onClick={() => {if (section !== "riders" && canLeave()) {setUnsaved(false); setRoadUnsaved(false); setSection("riders");}}}
                className="min-h-11 min-w-0 rounded-lg border px-2 text-sm font-semibold aria-pressed:bg-[#7a1625] aria-pressed:text-white">Riders</button>
            {canManage && <button type="button" aria-pressed={section === "zones"} onClick={() => setSection("zones")}
                className="min-h-11 min-w-0 rounded-lg border px-2 text-sm font-semibold aria-pressed:bg-[#7a1625] aria-pressed:text-white">Coverage & schedule</button>}
        </div>}
        {branch && (section === "riders" || !canManage
            ? <RiderDeviceRoster key={`riders:${profile.staffId}:${branch}`} path={`/api/admin/branches/${branch}/delivery-dispatch`}
                branchId={branch} authorization={authorization} canManage={canManage} onZoneSetup={() => setSection("zones")} />
            : <div key={`zones:${profile.staffId}:${branch}`} className="space-y-5">
                <RoadTopologyPanel branchId={branch} authorization={authorization} canReset={profile.roleName === "OWNER_ADMIN"} onUnsavedChange={setRoadUnsaved} zoneRevision={zoneRevision} />
                <DeliveryZonesSettings branchId={branch} authorization={authorization} onUnsavedChange={setUnsaved} onZonesChanged={() => setZoneRevision(value => value + 1)} />
            </div>)}
    </main>;
}
