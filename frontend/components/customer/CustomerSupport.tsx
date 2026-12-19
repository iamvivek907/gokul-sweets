"use client";

import Link from "next/link";
import {useRouter, useSearchParams} from "next/navigation";
import {useEffect, useRef, useState, type FormEvent} from "react";
import CustomerIdentityPanel, {type CustomerSession} from "@/components/customer/CustomerIdentityPanel";
import {useStorefrontConfiguration} from "@/hooks/useStorefrontFeatures";
import {T, useTranslation} from "@/lib/language";
import {formatBusinessTimestamp} from "@/lib/businessTime";
import {ApiError, apiClient} from "@/services/apiClient";

export type SupportCase = {
    reference: string;
    creationRequestKey?: string;
    orderNumber: string | null;
    category: string;
    state: string;
    priority: string;
    version: number;
    updatedAt: string;
    assignedStaffId?: number | null;
    needsStaffSince?: string | null;
    branchId?: number | null;
    backupRequired?: boolean;
};
export type SupportDetails = {case: SupportCase; history: {
    id: number; action: string; message: string | null; recordedAt: string;
    internal?: boolean; staffId?: number;
}[]};

const categories = {
    LATE: "Late or missing delivery",
    ITEMS: "Missing, wrong or damaged items",
    PAYMENT: "Payment or refund",
    GENERAL: "Something else",
};
const states: Record<string, string> = {
    NEW: "New", ASSIGNED: "Assigned", WAITING: "Waiting for your reply",
    RESOLVED: "Resolved", REOPENED: "Reopened",
};
const events: Record<string, string> = {
    OPENED: "Case opened", CUSTOMER_REPLY: "Your reply", REPLY: "Support reply",
    RESOLVE: "Case resolved", REOPEN: "Case reopened", REOPENED: "Reopening requested",
    ASSIGN: "Assigned",
};
const path = "/api/customer/identity/support";
const button = "min-h-11 rounded-xl border border-[#7a1625] px-4 py-2 font-semibold text-[#7a1625] disabled:opacity-50";

type CreateAttempt = {key: string; fingerprint: string};

function readAttempt(storageKey: string): CreateAttempt | null {
    if (!storageKey) return null;
    try {
        const attempt: unknown = JSON.parse(sessionStorage.getItem(storageKey) ?? "null");
        if (attempt && typeof attempt === "object" && "key" in attempt && "fingerprint" in attempt
            && typeof attempt.key === "string" && typeof attempt.fingerprint === "string") {
            return {key: attempt.key, fingerprint: attempt.fingerprint};
        }
    } catch { /* A browser without session storage can retry the current draft in memory. */ }
    return null;
}

export default function CustomerSupport() {
    const {features, error, retry} = useStorefrontConfiguration();
    const [session, setSession] = useState<CustomerSession | null>(null);
    const params = useSearchParams();
    const orderNumber = params.get("order") ?? "";
    const reference = params.get("case") ?? "";
    return <main className="mx-auto max-w-2xl space-y-5 px-4 pb-24 pt-6">
        <Link className="inline-flex min-h-11 items-center font-semibold text-[#7a1625]" href="/profile"><T text="Back to profile" /></Link>
        <h1 className="text-3xl font-bold text-[#241715]"><T text="Support" /></h1>
        {!features && <p role="status">{error ?? <T text="Loading support…" />}
            {error && <button type="button" className={button} onClick={retry}><T text="Try again" /></button>}
        </p>}
        {features && !features.customerSupport && <p><T text="Online support is currently unavailable." /></p>}
        {!!features?.customerSupport && <>
            <div className={session?.authenticated ? "hidden" : undefined}>
                <CustomerIdentityPanel onSessionChange={setSession} />
            </div>
            {session?.authenticated && <Issues key={session.checkoutScope ?? session.phone}
                orderNumber={orderNumber} reference={reference} accountScope={session.checkoutScope ?? ""} />}
        </>}
    </main>;
}

function Issues({orderNumber, reference, accountScope}: {
    orderNumber: string; reference: string; accountScope: string;
}) {
    const router = useRouter();
    const t = useTranslation();
    const [category, setCategory] = useState<keyof typeof categories>("GENERAL");
    const [text, setText] = useState("");
    const [reply, setReply] = useState("");
    const [busy, setBusy] = useState(false);
    const [createOpen, setCreateOpen] = useState(!!orderNumber);
    const [offset, setOffset] = useState(0);
    const [reload, setReload] = useState(0);
    const [failure, setFailure] = useState("");
    const [data, setData] = useState<{key: string; cases: SupportCase[]; detail: SupportDetails | null}>();
    const action = useRef<AbortController | null>(null);
    const request = `${reference}:${offset}:${reload}`;
    const current = data?.key === request ? data : undefined;
    const details = current?.detail;
    const existing = current?.cases.find(item => item.orderNumber === orderNumber && item.state !== "RESOLVED");
    const storageKey = accountScope ? `gokul-support-attempt:${accountScope}:${orderNumber}` : "";
    const volatileAttempt = useRef<CreateAttempt | null>(null);
    const readCase = reference ? `${path}/${encodeURIComponent(reference)}` : "";

    useEffect(() => {
        const controller = new AbortController();
        const options = {credentials: "include" as const, signal: controller.signal};
        void Promise.all([
            apiClient<SupportCase[]>(`${path}?offset=${offset}`, options),
            readCase ? apiClient<SupportDetails>(readCase, options) : Promise.resolve(null),
        ]).then(async ([cases, detail]) => {
            if (controller.signal.aborted) return;
            const recovered = detail?.case;
            if (recovered?.creationRequestKey) {
                const recoveredKey = accountScope ? `gokul-support-attempt:${accountScope}:${recovered.orderNumber ?? ""}` : "";
                const pending = readAttempt(recoveredKey) ?? volatileAttempt.current;
                if (pending) {
                    let matched = pending.key === recovered.creationRequestKey;
                    if (!matched) {
                        try {
                            const result = await apiClient<{matched: boolean}>(
                                `${readCase}/attempts/${encodeURIComponent(pending.key)}`, {
                                    ...options, signal: AbortSignal.any([controller.signal, AbortSignal.timeout(8000)]),
                                });
                            matched = result.matched;
                        } catch { /* Keep the retry key if its result could not be confirmed. */ }
                    }
                    if (controller.signal.aborted) return;
                    if (matched && readAttempt(recoveredKey)?.key === pending.key) {
                        try { sessionStorage.removeItem(recoveredKey); } catch { /* Storage is optional. */ }
                    }
                    if (matched && volatileAttempt.current?.key === pending.key) volatileAttempt.current = null;
                }
            }
            setData({key: request, cases, detail});
        }).catch(() => {
            if (!controller.signal.aborted) setFailure("Could not load your support cases.");
        });
        return () => controller.abort();
    }, [accountScope, offset, readCase, request]);

    useEffect(() => () => action.current?.abort(), []);

    function refresh() {
        setFailure("");
        setReload(value => value + 1);
    }

    async function change(event: FormEvent, isReply: boolean) {
        event.preventDefault();
        if (action.current) return;
        const controller = new AbortController();
        action.current = controller;
        setFailure("");
        setBusy(true);
        const options = {method: "POST", credentials: "include" as const, signal: controller.signal};
        try {
            if (isReply && details) {
                const next = await apiClient<SupportDetails>(readCase, {...options,
                    body: JSON.stringify({version: details.case.version,
                        action: details.case.state === "RESOLVED" ? "REOPEN" : "REPLY", message: reply})});
                if (!controller.signal.aborted) {
                    setData(value => value ? {...value, detail: next} : value);
                    setReply("");
                }
            } else if (!isReply) {
                const payload = {orderNumber: orderNumber || null, category, message: text.trim()};
                const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(JSON.stringify(payload)));
                if (controller.signal.aborted) return;
                const fingerprint = Array.from(new Uint8Array(digest), byte => byte.toString(16).padStart(2, "0")).join("");
                const previous = volatileAttempt.current ?? readAttempt(storageKey);
                const attempt = previous?.fingerprint === fingerprint
                    ? previous
                    : {key: crypto.randomUUID(), fingerprint};
                volatileAttempt.current = attempt;
                if (storageKey) {
                    try { sessionStorage.setItem(storageKey, JSON.stringify(attempt)); } catch { /* In-memory retry remains available. */ }
                }
                const item = await apiClient<{reference: string}>(path, {...options, body: JSON.stringify({
                    requestKey: attempt.key, ...payload,
                })});
                if (!controller.signal.aborted) {
                    if (storageKey) {
                        try { sessionStorage.removeItem(storageKey); } catch { /* already saved on the server */ }
                    }
                    volatileAttempt.current = null;
                    setText("");
                    setCreateOpen(false);
                    router.replace(`/profile/support?case=${encodeURIComponent(item.reference)}`);
                }
            }
        } catch (error) {
            if (!controller.signal.aborted && isReply && error instanceof ApiError && error.status === 409) {
                setFailure(error.message);
                return;
            }
            if (!controller.signal.aborted) setFailure(isReply
                ? "Could not confirm your reply. Refresh the case before sending it again."
                : "Could not confirm your case. Retry to recover the same reference.");
        } finally {
            action.current = null;
            if (!controller.signal.aborted) setBusy(false);
        }
    }

    return <>
        {!createOpen && !reference && <button className={button} onClick={() => setCreateOpen(true)}><T text="Raise an issue" /></button>}
        {createOpen && !reference && (existing
            ? <p><Link className="font-semibold text-[#7a1625] underline" href={`/profile/support?case=${existing.reference}`}><T text="View the open issue for this order" /></Link></p>
            : <form className="space-y-4 rounded-2xl border bg-white p-5" onSubmit={event => void change(event, false)}>
                <h2 className="text-xl font-bold"><T text={orderNumber ? "Get help with this order" : "Raise an issue"} /></h2>
                {orderNumber && <p className="text-sm"><T text="Order" /> {orderNumber}</p>}
                <label className="block font-medium"><T text="What went wrong?" />
                    <select className="mt-1 block min-h-11 w-full rounded-lg border px-3" disabled={busy} value={category}
                        onChange={event => setCategory(event.target.value as keyof typeof categories)}>
                        {Object.entries(categories).map(([value, label]) => <option key={value} value={value}>{t(label)}</option>)}
                    </select>
                </label>
                <label className="block font-medium"><T text="Tell us what happened" />
                    <textarea className="mt-1 block w-full rounded-lg border p-3" minLength={1} maxLength={2000} rows={4}
                        required disabled={busy} value={text} onChange={event => setText(event.target.value)} />
                </label>
                <button className={button} disabled={busy || !text.trim()}><T text={busy ? "Sending…" : "Send issue"} /></button>
            </form>)}
        {failure && <div className="rounded-xl bg-amber-50 p-4" role="alert"><T text={failure} />{" "}
            <button type="button" className="min-h-11 font-semibold underline" onClick={refresh}><T text="Refresh" /></button>
        </div>}
        {!current && !failure && <p role="status"><T text="Loading support…" /></p>}
        {details && <section className="space-y-4 rounded-2xl border bg-white p-5" aria-labelledby="support-case">
            <h2 className="text-xl font-bold" id="support-case"><T text={categories[details.case.category as keyof typeof categories] ?? "Support"} /></h2>
            <div className="rounded-lg bg-stone-50 p-3 text-sm">
                <p className="font-semibold"><T text={states[details.case.state] ?? details.case.state} /></p>
                <p className="break-all"><T text="Case reference" /> {details.case.reference}</p>
            </div>
            <ol className="space-y-3">{details.history.map(event => <li key={event.id} className="border-b pb-3">
                <div className="flex flex-wrap justify-between gap-2 text-sm"><strong><T text={events[event.action] ?? event.action} /></strong>
                    <time dateTime={event.recordedAt}>{formatBusinessTimestamp(event.recordedAt, {dateStyle: "medium", timeStyle: "short"})}</time>
                </div>
                {event.message && <p className="mt-1 whitespace-pre-wrap break-words">{event.message}</p>}
            </li>)}</ol>
            <form className="space-y-2" onSubmit={event => void change(event, true)}>
                <label className="block"><T text={details.case.state === "RESOLVED" ? "Why do you still need help?" : "Your reply"} />
                    <textarea rows={3} className="mt-1 block w-full rounded-lg border p-3" maxLength={2000} required
                        disabled={busy} value={reply} onChange={event => setReply(event.target.value)} />
                </label>
                <button className={button} disabled={busy || !reply.trim()}>
                    <T text={details.case.state === "RESOLVED" ? "Request reopening" : "Send reply"} />
                </button>
            </form>
        </section>}
        <section aria-labelledby="my-issues" className="space-y-2">
            <h2 id="my-issues" className="text-xl font-bold"><T text="My issues" /></h2>
            {current?.cases.length === 0 && <p><T text="You have no cases on this page." /></p>}
            {current?.cases.map(item => <Link key={item.reference}
                className="flex min-h-14 flex-wrap items-center justify-between gap-2 rounded-xl border bg-white px-4 py-3"
                aria-current={item.reference === reference ? "page" : undefined}
                href={`/profile/support?case=${item.reference}`}>
                <strong><T text={categories[item.category as keyof typeof categories] ?? "Support"} /></strong>
                <span className="text-sm"><T text={states[item.state] ?? item.state} /></span>
            </Link>)}
            <div className="flex gap-2">
                {offset > 0 && <button className={button} onClick={() => setOffset(value => value - 30)}><T text="Previous" /></button>}
                {current?.cases.length === 30 && <button className={button} onClick={() => setOffset(value => value + 30)}><T text="Next" /></button>}
            </div>
        </section>
    </>;
}
