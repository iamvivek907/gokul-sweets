"use client";

import {useCallback, useEffect, useRef, useState} from "react";
import {adminFetch} from "@/services/adminApi";

type Trip = {id: string; display_name: string; estimated_payout: number; deliveries: number; updated_at: string; rescue_amount: number | null};
type Request = {
    id: string; display_name: string; amount: number; method: "CASH" | "UPI" | "BANK";
    state: "REQUESTED" | "PROCESSING" | "PAID" | "DECLINED";
    destination_label: string | null; reference: string | null; mine: boolean; recoverable: boolean | null;
    requested_at: string; resolved_at: string | null;
};
type Queue = {trips: Trip[]; requests: Request[]; hasNext?: boolean};
const rupees = new Intl.NumberFormat("en-IN", {style: "currency", currency: "INR"});
const date = new Intl.DateTimeFormat("en-IN", {dateStyle: "medium", timeStyle: "short", timeZone: "Asia/Kolkata"});
const button = "min-h-11 rounded-lg border border-stone-300 px-3 py-2 font-semibold disabled:opacity-50";
const field = "min-h-11 rounded-lg border border-stone-300 p-2";

export default function RiderPayoutPanel({branchId, authorization, canReconcile}: {branchId: number; authorization: string; canReconcile: boolean}) {
    const [queue, setQueue] = useState<Queue>();
    const [hidden, setHidden] = useState(false);
    const [message, setMessage] = useState("");
    const [version, setVersion] = useState(0);
    const [page, setPage] = useState(0);
    const [loadedPage, setLoadedPage] = useState<number>();
    const [busy, setBusy] = useState(false);
    const [selected, setSelected] = useState<Request>();
    const [destination, setDestination] = useState("");
    const [verified, setVerified] = useState(false);
    const [reference, setReference] = useState("");
    const [recoveryNote, setRecoveryNote] = useState("");
    const [reconciling, setReconciling] = useState(false);
    const [resuming, setResuming] = useState(false);
    const attempts = useRef(new Map<string, string>());
    const [localAttempts, setLocalAttempts] = useState<string[]>([]);
    const path = `/api/admin/branches/${branchId}/rider-payouts`;

    const close = useCallback(() => {
        setSelected(undefined);
        setDestination("");
        setVerified(false);
        setReference("");
        setRecoveryNote("");
    }, []);

    useEffect(() => {
        const request = new AbortController();
        async function loadPage() {
            try {
                const response = await adminFetch(`${path}?page=${page}`, authorization, {signal: request.signal});
                if (request.signal.aborted) return;
                if (response.status === 404) {
                    close();
                    setHidden(true);
                    return;
                }
                if (!response.ok) throw new Error();
                const data = await response.json() as Queue;
                if (request.signal.aborted) return;
                setQueue(data);
                setLoadedPage(page);
                setHidden(false);
            } catch {
                if (!request.signal.aborted) setMessage("Could not load rider payouts. Refresh to retry.");
            }
        }
        void loadPage();
        return () => request.abort();
    }, [path, authorization, version, page, close]);

    const selectedId = selected?.id;
    useEffect(() => {
        if (!selectedId) return;
        const id = selectedId;
        const controller = new AbortController();
        let loading = false;
        function invalidateAttempt() {
            attempts.current.delete(id);
            setLocalAttempts([...attempts.current.keys()]);
            close();
            setVersion(value => value + 1);
            setMessage("This payout changed. Review its current status before moving any money.");
        }
        async function refresh() {
            if (loading || document.visibilityState !== "visible") return;
            loading = true;
            try {
                const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(4000)]);
                const response = await adminFetch(`${path}/${id}`, authorization, {signal});
                if (controller.signal.aborted) return;
                if (response.status === 404) {
                    invalidateAttempt();
                    return;
                }
                if (!response.ok) throw new Error();
                const current = await response.json() as Request;
                if (controller.signal.aborted) return;
                const attempt = attempts.current.get(id);
                if (current.state !== "PROCESSING"
                    || (reconciling ? !current.recoverable : !current.mine || !attempt)) {
                    invalidateAttempt();
                    return;
                }
                if (!reconciling && attempt) {
                    const details = await adminFetch(`${path}/${id}/destination`, authorization, {
                        signal, headers: {"X-Payout-Attempt": attempt},
                    });
                    if (controller.signal.aborted) return;
                    if (details.status === 404) {
                        invalidateAttempt();
                        return;
                    }
                    if (!details.ok) throw new Error();
                    const body = await details.json() as {details: string};
                    if (controller.signal.aborted) return;
                    setDestination(body.details);
                }
                setVerified(true);
            } catch {
                if (!controller.signal.aborted) {
                    close();
                    setMessage("Could not verify the active payout. Reopen it and check the existing payment before moving any money.");
                }
            } finally {
                loading = false;
            }
        }
        function onVisibility() {
            if (document.visibilityState === "visible") void refresh();
            else {
                controller.abort();
                close();
            }
        }
        void refresh();
        const timer = window.setInterval(() => void refresh(), 4000);
        document.addEventListener("visibilitychange", onVisibility);
        return () => {
            controller.abort();
            window.clearInterval(timer);
            document.removeEventListener("visibilitychange", onVisibility);
        };
    }, [path, authorization, version, selectedId, reconciling, close]);

    async function send(suffix: string, body: object, onConflict?: () => void) {
        setBusy(true);
        setMessage("");
        try {
            const response = await adminFetch(path + suffix, authorization, {
                method: "POST", headers: {"Content-Type": "application/json"}, body: JSON.stringify(body),
            });
            setVersion(value => value + 1);
            if (!response.ok) {
                if (response.status === 409) onConflict?.();
                setMessage(response.status === 409
                    ? "This payout or transfer reference has already been handled. Check the refreshed list."
                    : "The change could not be saved. Check the details and retry.");
                return false;
            }
            return true;
        } catch {
            setVersion(value => value + 1);
            setMessage("The outcome is uncertain. Check the refreshed list before attempting payment.");
            return false;
        } finally {
            setBusy(false);
        }
    }

    async function open(row: Request) {
        close();
        setReconciling(false);
        let attempt = attempts.current.get(row.id);
        setResuming(Boolean(attempt));
        if (!attempt) {
            attempt = crypto.randomUUID();
            attempts.current.set(row.id, attempt);
            setLocalAttempts([...attempts.current.keys()]);
        }
        if (!await send(`/${row.id}`, {action: "START", attempt}, () => {
            attempts.current.delete(row.id);
            setLocalAttempts([...attempts.current.keys()]);
        })) return;
        setSelected({...row, state: "PROCESSING", mine: true});
    }

    function reconcile(row: Request) {
        close();
        setResuming(false);
        setReconciling(true);
        setSelected(row);
    }

    async function resolve(action: "PAID" | "DECLINED") {
        if (!selected || !verified) return;
        const question = action === "PAID" ? "Confirm you verified that the rider received the money?"
            : "Confirm you verified that no payment is pending or completed?";
        if (!window.confirm(question)) return;
        if (await send(`/${selected.id}`, {action: reconciling ? `RECOVER_${action}` : action,
            reference, recoveryNote: reconciling ? recoveryNote : undefined,
            attempt: reconciling ? undefined : attempts.current.get(selected.id)})) {
            attempts.current.delete(selected.id);
            setLocalAttempts([...attempts.current.keys()]);
            close();
        }
    }

    if (hidden) return null;
    return <section className="space-y-4 rounded-xl border bg-white p-4" aria-labelledby="rider-payout-title">
        <div className="flex flex-wrap items-center justify-between gap-3">
            <h2 className="text-xl font-bold" id="rider-payout-title">Rider payouts</h2>
            <button className={button} disabled={busy} onClick={() => {setDestination("");setVerified(false);setVersion(value => value + 1);}}>Refresh payouts</button>
        </div>
        {message && <p role="alert">{message}</p>}
        {!queue && !message && <p role="status">Loading rider payouts…</p>}
        {selected && <section className="space-y-3 rounded-lg border border-emerald-800 bg-emerald-50 p-4">
            <h3 className="font-bold">{selected.display_name} · {rupees.format(selected.amount)}</h3>
            {!verified ? <p role="status">Checking the current payment status…</p>
                : reconciling ? <p>Verify the original payment in the bank, UPI or cash records. Record what happened here.</p>
                : resuming ? <p>Check the original payment before sending any money. Record an existing payment using its reference.</p>
                : selected.method === "CASH" ? <p>Hand the rider the cash before recording payment.</p>
                : <><p>Send the amount through your bank or UPI app. Enter the verified transfer reference after it settles.</p>
                </>}
            {verified && !reconciling && destination && <dl className="rounded border bg-white p-2">
                        {destination.split("\n").map((value, index) => <div key={index}>
                            <dt className="font-semibold">{selected.method === "UPI" ? "UPI ID" : ["Account holder", "Account number", "IFSC"][index]}</dt>
                            <dd className="break-all">{value}</dd>
                        </div>)}
                    </dl>}
            {reconciling && <label className="block">How did you verify the outcome?
                <textarea className={`${field} block w-full`} value={recoveryNote} onChange={event => setRecoveryNote(event.target.value)} maxLength={240}/>
            </label>}
            <label className="block">Receipt, transfer reference, or reason
                <input className={`${field} block w-full`} value={reference} onChange={event => setReference(event.target.value)} maxLength={120}/>
            </label>
            <div className="flex flex-wrap gap-2">
                <button className={button} disabled={busy || !verified || reference.trim().length < 3 ||
                    (reconciling ? recoveryNote.trim().length < 10 : selected.method !== "CASH" && !destination)}
                    onClick={() => void resolve("PAID")}>Record as paid</button>
                <button className={button} disabled={busy || !verified || reference.trim().length < 3 || (reconciling && recoveryNote.trim().length < 10)}
                    onClick={() => void resolve("DECLINED")}>Decline and release funds</button>
                <button className={button} disabled={busy} onClick={close}>Close</button>
            </div>
        </section>}
        {queue && <>
            <h3 className="font-semibold">Payout requests</h3>
            {loadedPage !== page && <p role="status">Loading payouts…</p>}
            {loadedPage === page && !queue.requests.length && <p>No payout requests on this page.</p>}
            <ul className="space-y-2">
                {loadedPage === page && queue.requests.map(row => <li key={row.id} className="flex flex-wrap items-center justify-between gap-2 rounded-lg border p-3">
                    <div>
                        <p className="font-semibold">{row.display_name} · {rupees.format(row.amount)}</p>
                        <p>{row.method === "CASH" ? "Cash" : row.destination_label} · {row.state.toLowerCase()}</p>
                        <p className="text-sm text-stone-700">{date.format(new Date(row.resolved_at ?? row.requested_at))}{row.reference && ` · ${row.reference}`}</p>
                    </div>
                    {(row.state === "REQUESTED" || (row.state === "PROCESSING" && row.mine && localAttempts.includes(row.id))) &&
                        <button className={button} disabled={busy} onClick={() => void open(row)}>
                            {row.state === "REQUESTED" ? "Start payment" : "Resume payment"}
                        </button>}
                    {canReconcile && row.state === "PROCESSING" && <div>
                        <button className={button} disabled={busy || !row.recoverable} onClick={() => reconcile(row)}>Reconcile payment</button>
                        {!row.recoverable && <p className="text-xs text-stone-600">Available 10 minutes after payment started. Refresh to check.</p>}
                    </div>}
                </li>)}
            </ul>
            {(page > 0 || queue.hasNext) && <nav className="flex flex-wrap items-center gap-3" aria-label="Payout pages">
                <button className={button} disabled={busy || page === 0}
                    onClick={() => setPage(current => current - 1)}>Previous page</button>
                <span>Page {page + 1}</span>
                <button className={button} disabled={busy || loadedPage !== page || !queue.hasNext}
                    onClick={() => setPage(current => current + 1)}>Next page</button>
            </nav>}
            <details>
                <summary className="min-h-11 cursor-pointer font-semibold">Confirm trip earnings ({queue.trips.length})</summary>
                <ul className="space-y-2">
                    {queue.trips.map(trip => <li key={trip.id} className="rounded-lg border p-3">
                        <p className="font-semibold">{trip.display_name} · {trip.deliveries} delivered</p>
                        <p>{trip.rescue_amount == null ? `Estimated ${rupees.format(trip.estimated_payout)}`
                            : `Rescue compensation ${rupees.format(trip.rescue_amount)}`} · {date.format(new Date(trip.updated_at))}</p>
                        <form className="flex flex-wrap items-end gap-2" onSubmit={event => {
                            event.preventDefault();
                            const amount = trip.rescue_amount ?? Number(new FormData(event.currentTarget).get("amount"));
                            if (amount > 0 && window.confirm(`Confirm ${rupees.format(amount)} as withdrawable earnings?`)) {
                                void send(`/trips/${trip.id}`, {amount});
                            }
                        }}>
                            {trip.rescue_amount == null && <label>Confirmed amount (₹)<input className={`${field} block`} name="amount" type="number" min="0.01" step="0.01" required/></label>}
                            <button className={button} disabled={busy}>Confirm earnings</button>
                        </form>
                    </li>)}
                </ul>
            </details>
        </>}
    </section>;
}
