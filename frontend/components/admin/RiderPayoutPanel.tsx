"use client";

import {useEffect, useState} from "react";
import {adminFetch} from "@/services/adminApi";

type Trip = {id: string; display_name: string; estimated_payout: number; deliveries: number; updated_at: string};
type Request = {
    id: string; display_name: string; amount: number; method: "CASH" | "UPI" | "BANK";
    state: "REQUESTED" | "PROCESSING" | "PAID" | "DECLINED";
    destination_label: string | null; reference: string | null; mine: boolean;
    requested_at: string; resolved_at: string | null;
};
type Queue = {trips: Trip[]; requests: Request[]};
const rupees = new Intl.NumberFormat("en-IN", {style: "currency", currency: "INR"});
const date = new Intl.DateTimeFormat("en-IN", {dateStyle: "medium", timeStyle: "short", timeZone: "Asia/Kolkata"});
const button = "min-h-11 rounded-lg border border-stone-300 px-3 py-2 font-semibold disabled:opacity-50";
const field = "min-h-11 rounded-lg border border-stone-300 p-2";

export default function RiderPayoutPanel({branchId, authorization}: {branchId: number; authorization: string}) {
    const [queue, setQueue] = useState<Queue>();
    const [hidden, setHidden] = useState(false);
    const [message, setMessage] = useState("");
    const [version, setVersion] = useState(0);
    const [busy, setBusy] = useState(false);
    const [selected, setSelected] = useState<Request>();
    const [destination, setDestination] = useState("");
    const [reference, setReference] = useState("");
    const path = `/api/admin/branches/${branchId}/rider-payouts`;

    useEffect(() => {
        const request = new AbortController();
        void adminFetch(path, authorization, {signal: request.signal}).then(async response => {
            if (response.status === 404) {
                setHidden(true);
                return;
            }
            if (!response.ok) throw new Error();
            const data = await response.json() as Queue;
            if (!request.signal.aborted) setQueue(data);
        }).catch(() => {
            if (!request.signal.aborted) setMessage("Could not load rider payouts. Refresh to retry.");
        });
        return () => request.abort();
    }, [path, authorization, version]);

    async function send(suffix: string, body: object) {
        setBusy(true);
        setMessage("");
        try {
            const response = await adminFetch(path + suffix, authorization, {
                method: "POST", headers: {"Content-Type": "application/json"}, body: JSON.stringify(body),
            });
            setVersion(value => value + 1);
            if (!response.ok) {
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
        setDestination("");
        setReference("");
        if (row.state === "REQUESTED" && !await send(`/${row.id}`, {action: "START"})) return;
        setSelected({...row, state: "PROCESSING", mine: true});
        if (row.method === "CASH") return;
        setBusy(true);
        try {
            const response = await adminFetch(`${path}/${row.id}/destination`, authorization);
            if (!response.ok) throw new Error();
            setDestination((await response.json() as {details: string}).details);
        } catch {
            setMessage("Could not load the saved payment details. Reopen the payout to try again.");
        } finally {
            setBusy(false);
        }
    }

    if (hidden) return null;
    return <section className="space-y-4 rounded-xl border bg-white p-4" aria-labelledby="rider-payout-title">
        <div className="flex flex-wrap items-center justify-between gap-3">
            <h2 className="text-xl font-bold" id="rider-payout-title">Rider payouts</h2>
            <button className={button} disabled={busy} onClick={() => setVersion(value => value + 1)}>Refresh payouts</button>
        </div>
        {message && <p role="alert">{message}</p>}
        {!queue && !message && <p role="status">Loading rider payouts…</p>}
        {selected && <section className="space-y-3 rounded-lg border border-emerald-800 bg-emerald-50 p-4">
            <h3 className="font-bold">{selected.display_name} · {rupees.format(selected.amount)}</h3>
            {selected.method === "CASH" ? <p>Hand the rider the cash before recording payment.</p>
                : <><p>Send the amount through your bank or UPI app. Enter the verified transfer reference after it settles.</p>
                    {destination && <dl className="rounded border bg-white p-2">
                        {destination.split("\n").map((value, index) => <div key={index}>
                            <dt className="font-semibold">{selected.method === "UPI" ? "UPI ID" : ["Account holder", "Account number", "IFSC"][index]}</dt>
                            <dd className="break-all">{value}</dd>
                        </div>)}
                    </dl>}
                </>}
            <label className="block">Receipt, transfer reference, or reason
                <input className={`${field} block w-full`} value={reference} onChange={event => setReference(event.target.value)} maxLength={120}/>
            </label>
            <div className="flex flex-wrap gap-2">
                <button className={button} disabled={busy || reference.trim().length < 3 || (selected.method !== "CASH" && !destination)}
                    onClick={async () => {
                        if (!window.confirm("Confirm the rider has been paid?")) return;
                        if (await send(`/${selected.id}`, {action: "PAID", reference})) {
                            setSelected(undefined);
                            setDestination("");
                            setReference("");
                        }
                    }}>Record as paid</button>
                <button className={button} disabled={busy || reference.trim().length < 3}
                    onClick={async () => {
                        if (!window.confirm("Confirm that no money was transferred?")) return;
                        if (await send(`/${selected.id}`, {action: "DECLINED", reference})) {
                            setSelected(undefined);
                            setDestination("");
                            setReference("");
                        }
                    }}>Decline and release funds</button>
                <button className={button} disabled={busy} onClick={() => {setSelected(undefined); setDestination(""); setReference("");}}>Close</button>
            </div>
        </section>}
        {queue && <>
            <h3 className="font-semibold">Payout requests</h3>
            {!queue.requests.length && <p>No payout requests yet.</p>}
            <ul className="space-y-2">
                {queue.requests.map(row => <li key={row.id} className="flex flex-wrap items-center justify-between gap-2 rounded-lg border p-3">
                    <div>
                        <p className="font-semibold">{row.display_name} · {rupees.format(row.amount)}</p>
                        <p>{row.method === "CASH" ? "Cash" : row.destination_label} · {row.state.toLowerCase()}</p>
                        <p className="text-sm text-stone-700">{date.format(new Date(row.resolved_at ?? row.requested_at))}{row.reference && ` · ${row.reference}`}</p>
                    </div>
                    {(row.state === "REQUESTED" || (row.state === "PROCESSING" && row.mine)) &&
                        <button className={button} disabled={busy} onClick={() => void open(row)}>
                            {row.state === "REQUESTED" ? "Start payment" : "Resume payment"}
                        </button>}
                </li>)}
            </ul>
            <details>
                <summary className="min-h-11 cursor-pointer font-semibold">Confirm trip earnings ({queue.trips.length})</summary>
                <ul className="space-y-2">
                    {queue.trips.map(trip => <li key={trip.id} className="rounded-lg border p-3">
                        <p className="font-semibold">{trip.display_name} · {trip.deliveries} delivered</p>
                        <p>Estimated {rupees.format(trip.estimated_payout)} · {date.format(new Date(trip.updated_at))}</p>
                        <form className="flex flex-wrap items-end gap-2" onSubmit={event => {
                            event.preventDefault();
                            const amount = Number(new FormData(event.currentTarget).get("amount"));
                            if (amount > 0 && window.confirm(`Confirm ${rupees.format(amount)} as withdrawable earnings?`)) {
                                void send(`/trips/${trip.id}`, {amount});
                            }
                        }}>
                            <label>Confirmed amount (₹)<input className={`${field} block`} name="amount" type="number" min="0.01" step="0.01" required/></label>
                            <button className={button} disabled={busy}>Confirm earnings</button>
                        </form>
                    </li>)}
                </ul>
            </details>
        </>}
    </section>;
}
