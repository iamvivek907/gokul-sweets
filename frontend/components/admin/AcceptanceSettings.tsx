"use client";

import {useEffect, useState} from "react";
import {adminFetch} from "@/services/adminApi";
import {T} from "@/lib/language";

type Policy = {enabled: boolean; deadlineSeconds: number; dutyLeadId: number; backupId: number; managerId: number};
type Settings = {available: boolean; policy: Policy | null; paused: boolean; pauseToken?: string | null; lastTimeoutAt?: string | null; roster: {
    id: number; name: string; manager: boolean
}[]};
const empty: Policy = {enabled: false, deadlineSeconds: 180, dutyLeadId: 0, backupId: 0, managerId: 0};
const positions = [
    ["dutyLeadId", "Duty lead"], ["backupId", "Backup"], ["managerId", "Manager"]
] as const;

export default function AcceptanceSettings({branchId, authorization, pauseOnly}: {
    branchId: number; authorization: string; pauseOnly: boolean;
}) {
    const [settings, setSettings] = useState<Settings | null>(null);
    const [draft, setDraft] = useState(empty);
    const [notice, setNotice] = useState("");
    const [reviewedPause, setReviewedPause] = useState<string | null>(null);
    const [busy, setBusy] = useState(false);
    const [revision, setRevision] = useState(0);
    const path = `/api/admin/order-acceptance/branches/${branchId}`;

    useEffect(() => {
        const controller = new AbortController();
        let loading = false;
        let initialized = false;
        async function load() {
            if (loading) return;
            loading = true;
            try {
                const response = await adminFetch(path, authorization, {
                    signal: AbortSignal.any([controller.signal, AbortSignal.timeout(8000)])
                });
                if (!response.ok) throw new Error("Could not load acceptance settings.");
                const next = await response.json() as Settings;
                if (controller.signal.aborted) return;
                setSettings(next);
                if (!pauseOnly && !initialized) setDraft(next.policy ?? empty);
                initialized = true;
            } catch {
                if (!controller.signal.aborted) setNotice("Could not load acceptance settings.");
            } finally {
                loading = false;
            }
        }
        void load();
        const refreshOnReturn = () => {if (document.visibilityState === "visible") void load();};
        const refresh = window.setInterval(refreshOnReturn, 15000);
        document.addEventListener("visibilitychange", refreshOnReturn);
        return () => {
            controller.abort();
            window.clearInterval(refresh);
            document.removeEventListener("visibilitychange", refreshOnReturn);
        };
    }, [path, authorization, pauseOnly, revision]);

    async function save(action: "configure" | "resume") {
        if (busy) return;
        const pauseToken = reviewedPause;
        if (action === "resume" && (!pauseToken || pauseToken !== settings?.pauseToken)) return;
        if (action === "configure" && new Set([draft.dutyLeadId, draft.backupId, draft.managerId]).size !== 3) {
            setNotice("Choose three different staff members.");
            return;
        }
        setBusy(true);
        setNotice("");
        try {
            const response = await adminFetch(action === "resume" ? `${path}/resume?pauseToken=${encodeURIComponent(pauseToken!)}` : path, authorization, {
                method: action === "resume" ? "POST" : "PUT",
                headers: {"Content-Type": "application/json"},
                body: action === "configure" ? JSON.stringify(draft) : undefined,
                signal: AbortSignal.timeout(12000)
            });
            if (action === "resume" && response.status === 409) {
                setReviewedPause(null);
                setSettings(previous => previous ? {...previous, pauseToken: null} : previous);
                setNotice("The checkout pause changed. Review the latest branch status before resuming.");
                setRevision(value => value + 1);
                return;
            }
            if (!response.ok) throw new Error("Acceptance settings could not be saved.");
            setReviewedPause(null);
            setNotice(action === "resume" ? "Branch checkout resumed." : "Acceptance settings saved.");
            setRevision(value => value + 1);
        } catch {
            setNotice("Could not confirm the change. Refresh the page before retrying.");
        } finally {
            setBusy(false);
        }
    }

    if (!settings?.available && !settings?.paused) return notice ? <p role="status"><T text={notice}/></p> : null;
    return <details className="mb-4 rounded-xl border border-stone-300 bg-white p-4 text-stone-900" open={settings.paused || undefined}>
        <summary className="min-h-11 cursor-pointer font-semibold"><T text="Branch acceptance settings"/></summary>
        {settings.paused && <div className="mb-4">
            <p><T text="Checkout is paused after a missed order. Confirm the branch is staffed before resuming."/></p>
            {settings.lastTimeoutAt && <p className="mt-1 text-sm">
                <T text="Latest missed order"/> <time dateTime={settings.lastTimeoutAt}>
                    {new Intl.DateTimeFormat("en-IN", {timeZone: "Asia/Kolkata", dateStyle: "medium", timeStyle: "medium"}).format(new Date(settings.lastTimeoutAt))} IST
                </time>
            </p>}
            {reviewedPause && reviewedPause !== settings.pauseToken &&
                <p role="status" className="mt-2"><T text="Another order timed out. Review the updated pause before confirming."/></p>}
            {reviewedPause && reviewedPause === settings.pauseToken
                ? <button type="button" disabled={busy} onClick={() => void save("resume")} className="mt-2 min-h-11 rounded-lg bg-[#7a1625] px-4 font-semibold text-white">
                    <T text="Confirm resume checkout"/>
                </button>
                : <button type="button" disabled={busy || !settings.pauseToken}
                    onClick={() => setReviewedPause(settings.pauseToken ?? null)}
                    className="mt-2 min-h-11 rounded-lg bg-[#7a1625] px-4 font-semibold text-white">
                    <T text="Resume checkout"/>
                </button>}
        </div>}
        {settings.available && <form onSubmit={event => {event.preventDefault(); void save("configure");}} className="grid gap-3">
            <label className="flex min-h-11 items-center gap-2">
                <input type="checkbox" checked={draft.enabled} onChange={event => setDraft({...draft, enabled: event.target.checked})}/>
                <T text="Require staff acceptance on newly paid orders"/>
            </label>
            <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
                {positions.map(([key, label]) => <label key={key} className="grid gap-1">
                    <T text={label}/>
                    <select required value={draft[key] || ""} onChange={event => setDraft({...draft, [key]: Number(event.target.value)})}
                        className="min-h-11 min-w-0 rounded-lg border border-stone-500 px-2">
                        <option value="">Select staff</option>
                        {settings.roster.filter(member => key !== "managerId" || member.manager)
                            .map(member => <option value={member.id} key={member.id}>{member.name}</option>)}
                    </select>
                </label>)}
                <label className="grid gap-1"><T text="Response deadline (seconds)"/>
                    <input className="min-h-11 min-w-0 rounded-lg border border-stone-500 px-2" type="number" min={180} max={900}
                        required value={draft.deadlineSeconds} onChange={event => setDraft({...draft, deadlineSeconds: Number(event.target.value)})}/>
                </label>
            </div>
            <button disabled={busy} className="min-h-11 justify-self-start rounded-lg bg-[#7a1625] px-4 font-semibold text-white"><T text="Save settings"/></button>
        </form>}
        {notice && <p role="status" className="mt-2"><T text={notice}/></p>}
    </details>;
}
