"use client";

import {useCallback, useEffect, useRef, useState, type FormEvent} from "react";
import {adminFetch} from "@/services/adminApi";

type Booking = {orderId: number; key: string; reference: string | null; state: string};
type Snapshot = {
    checkout: {paused: boolean; reason: string};
    cases: {orderId: number; orderNumber: string; kind: string; owner: string | null; since: string}[];
    bookings: Booking[];
    bookingOrderNumbers?: Record<number, string>;
    pilotEnabled?: boolean;
    audit: {action: string; reason: string; actor: string; at: string}[];
};
type Order = {orderId: number; orderNumber: string; orderStatus: string; returnedNeedsPreparation?: boolean};
type ExpiredReturns = {orders: Pick<Order, "orderId" | "orderNumber">[]; next: number | null};
type BookingAttempt = {order: number; key: string};
const labels: Record<string, string> = {
    STAFF_RESPONSE: "Staff response overdue", NO_RIDER: "Waiting for rider",
    CUSTODY: "Custody exception", PARTNER_UNCERTAIN: "Partner booking unconfirmed",
    REFUND: "Refund needs attention",
};
const inputClass = "min-h-11 rounded-lg border border-stone-300 bg-white px-3";
const buttonClass = "min-h-11 rounded-lg bg-[#7a1625] px-4 font-semibold text-white disabled:opacity-50";
const time = new Intl.DateTimeFormat("en-IN", {timeZone: "Asia/Kolkata", dateStyle: "short", timeStyle: "short"});

function bookingVersion(order: string, booking?: Booking) {
    return JSON.stringify([order, booking?.key, booking?.state, booking?.reference]);
}

export default function DeliveryOperationsPanel({path, authorization, rows, canPause, canDispatch, canComplete, canPrepare, refreshBoard}: {
    path: string; authorization: string; rows: Order[]; canPause: boolean;
    canDispatch: boolean; canComplete: boolean; canPrepare: boolean; refreshBoard: (signal: AbortSignal) => Promise<void>;
}) {
    const endpoint = `${path}/operations`;
    const scope = useRef<AbortController | null>(null);
    const command = useRef(false);
    const snapshots = useRef(0);
    const bookingDraft = useRef<BookingAttempt | null>(null);
    const [snapshot, setSnapshot] = useState<Snapshot | null>(null);
    const [message, setMessage] = useState("");
    const [busy, setBusy] = useState(false);
    const [order, setOrder] = useState("");
    const [returnSearch, setReturnSearch] = useState("");
    const [returnPage, setReturnPage] = useState({query: "", cursors: [0]});
    const [returnList, setReturnList] = useState<ExpiredReturns | null>(null);
    const [returnError, setReturnError] = useState("");
    const [returnRefresh, setReturnRefresh] = useState(0);

    const activeBooking = snapshot?.bookings.find(value => value.orderId === Number(order));
    const bookingScope = bookingVersion(order, activeBooking);
    const [selectedAction, setSelectedAction] = useState<{order: string; scope: string; value: string} | null>(null);
    const action = selectedAction?.scope === bookingScope ? selectedAction.value : "";
    const eligibleOrders = new Map<number, string>();
    if (snapshot) {
        for (const booking of snapshot.bookings) {
            if (booking.state === "COLLECTED" ? canComplete : canDispatch) {
                eligibleOrders.set(booking.orderId, snapshot.bookingOrderNumbers?.[booking.orderId]
                    ?? rows.find(row => row.orderId === booking.orderId)?.orderNumber
                    ?? `Order #${booking.orderId}`);
            }
        }
        if (canDispatch && snapshot.pilotEnabled !== false) {
            for (const row of rows) {
                if (row.orderStatus === "READY_FOR_DELIVERY"
                    && !snapshot.bookings.some(booking => booking.orderId === row.orderId)
                    && !row.returnedNeedsPreparation) {
                    eligibleOrders.set(row.orderId, row.orderNumber);
                }
            }
        }
    }


    const reload = useCallback(async (signal: AbortSignal) => {
        const revision = ++snapshots.current;
        const response = await adminFetch(endpoint, authorization, {signal});
        if (!response.ok) throw new Error("Delivery exceptions could not be loaded.");
        const data = await response.json() as Snapshot;
        if (signal.aborted || revision !== snapshots.current) return;
        const draft = bookingDraft.current;
        if (draft && data.bookings.some(value => value.orderId === draft.order)) {
            // This booking now has a server key. A later replacement needs its own key.
            bookingDraft.current = null;
        }
        setSnapshot(data);
        setSelectedAction(current => {
            if (!current || !current.scope) return current;
            const booking = data.bookings.find(value => value.orderId === Number(current.order));
            return current.scope === bookingVersion(current.order, booking) ? current : {...current, scope: ""};
        });
        return data;
    }, [endpoint, authorization]);

    useEffect(() => {
        const controller = new AbortController();
        scope.current = controller;
        function refresh() {
            if (command.current || document.visibilityState !== "visible") return;
            void reload(controller.signal).catch(() => {
                if (!controller.signal.aborted) setMessage("Could not refresh exceptions. Showing the last available snapshot.");
            });
        }
        refresh();
        const timer = window.setInterval(refresh, 15000);
        document.addEventListener("visibilitychange", refresh);
        return () => {
            controller.abort();
            window.clearInterval(timer);
            document.removeEventListener("visibilitychange", refresh);
        };
    }, [reload]);

    useEffect(() => {
        const controller = new AbortController();
        async function loadReturns() {
            try {
                const params = new URLSearchParams({
                    query: returnPage.query, after: String(returnPage.cursors.at(-1) ?? 0),
                });
                const response = await adminFetch(`${endpoint}/expired-returns?${params}`, authorization, {
                    signal: controller.signal,
                });
                if (!response.ok) throw new Error("Could not load returned parcels.");
                const result = await response.json() as ExpiredReturns;
                if (!Array.isArray(result.orders)) throw new Error("Returned parcel list is unavailable.");
                if (!controller.signal.aborted) {
                    setReturnList(result);
                    setReturnError("");
                }
            } catch {
                if (!controller.signal.aborted) setReturnError("Could not load returned parcels. Try again.");
            }
        }
        void loadReturns();
        const poll = window.setInterval(() => {
            if (document.visibilityState === "visible") void loadReturns();
        }, 15000);
        return () => {
            controller.abort();
            window.clearInterval(poll);
        };
    }, [endpoint, authorization, returnPage, returnRefresh]);

    async function update(url: string, body: object, attempt?: BookingAttempt) {
        const signal = scope.current?.signal;
        if (!signal || signal.aborted || command.current) return false;
        command.current = true;
        setBusy(true);
        setMessage("");
        try {
            const response = await adminFetch(url, authorization, {
                method: "PUT", headers: {"Content-Type": "application/json"}, body: JSON.stringify(body), signal,
            });
            if (!response.ok && response.status >= 500) throw new Error("ambiguous");
            if (!response.ok) {
                const current = await reload(signal);
                const draft = bookingDraft.current;
                if (response.status === 409 && current && attempt && draft?.key === attempt.key
                    && !current.bookings.some(value => value.orderId === attempt.order)) {
                    bookingDraft.current = null;
                }
                if (!signal.aborted) {
                    const error = await response.json().catch(() => null) as {message?: string} | null;
                    setMessage(error?.message || "Update rejected. Review the current branch or booking state.");
                }
                return false;
            }
            await reload(signal);
            if (signal.aborted) return false;
            if (attempt || url.endsWith("/reprepare")) await refreshBoard(signal).catch(() => undefined);
            if (signal.aborted) return false;
            if (url.endsWith("/reprepare") || attempt) setReturnRefresh(value => value + 1);
            setMessage("Dispatch record updated.");
            return true;
        } catch {
            if (!signal.aborted) {
                setMessage("Could not confirm the update. Check the current record before trying again.");
                await reload(signal).catch(() => undefined);
            }
            return false;
        } finally {
            if (!signal.aborted) {
                command.current = false;
                setBusy(false);
            }
        }
    }

    function submitBooking(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();
        const orderId = Number(order);
        if (!action || !eligibleOrders.has(orderId)) return;
        const form = event.currentTarget;
        const data = new FormData(form);
        const reason = String(data.get("reason") ?? "").trim();
        if (!reason) return;
        if (!activeBooking && bookingDraft.current?.order !== orderId) {
            bookingDraft.current = {order: orderId, key: crypto.randomUUID()};
        }
        const key = activeBooking?.key ?? bookingDraft.current?.key;
        if (!key) return;
        const reference = action === "COLLECTED" || action === "DELIVERED" || action === "RETURNED" || action === "RELEASED"
            ? activeBooking?.reference ?? null
            : String(data.get("reference") ?? "").trim() || activeBooking?.reference || null;
        void update(`${endpoint}/orders/${orderId}/partner`, {
            key, reference, state: action, reason, expectedBooking: activeBooking ?? null,
        }, {order: orderId, key})
            .then(saved => {
                if (saved) {
                    bookingDraft.current = null;
                    setSelectedAction(null);
                    setOrder("");
                }
            });
    }

    return <section className="space-y-4 rounded-2xl border border-stone-200 bg-[#fffaf5] p-4 sm:p-5" aria-label="Delivery exceptions">
        <div className="flex flex-wrap items-center justify-between gap-2">
            <h2 className="text-xl font-bold text-[#7a1625]">Delivery exceptions</h2>
            {snapshot && <span className="rounded-full bg-white px-3 py-1 text-sm font-semibold text-stone-800">
                {snapshot.checkout.paused ? "Delivery checkout paused" : "Delivery checkout open"}
            </span>}
        </div>
        {message && <p role="status" className="rounded-lg bg-white p-3 text-sm text-stone-800">{message}</p>}
        {snapshot && <>
            {snapshot.checkout.paused && <p className="text-sm text-stone-800">{snapshot.checkout.reason}</p>}
            {canPause && (snapshot.pilotEnabled !== false || snapshot.checkout.paused) && <form className="flex flex-wrap gap-2" onSubmit={event => {
                event.preventDefault();
                const form = event.currentTarget;
                const reason = new FormData(form).get("reason");
                void update(`${endpoint}/checkout`, {paused: !snapshot.checkout.paused, reason})
                    .then(saved => { if (saved) form.reset(); });
            }}>
                <input required maxLength={240} name="reason" aria-label="Checkout control reason" placeholder="Reason for checkout change" className={inputClass} />
                <button disabled={busy} className={buttonClass}>{snapshot.checkout.paused ? "Resume delivery checkout" : "Pause new delivery checkout"}</button>
            </form>}
            {snapshot.cases.length > 0 ? <ul className="grid gap-2 sm:grid-cols-2">{snapshot.cases.map(value =>
                <li key={`${value.orderId}:${value.kind}`} className="rounded-xl border border-stone-200 bg-white p-3 text-sm">
                    <strong>{labels[value.kind] ?? value.kind}</strong>
                    <p>{value.orderNumber} · {value.owner || "Branch owner needed"}</p>
                    <p className="text-stone-700">Since {time.format(new Date(value.since))} IST</p>
                </li>)}</ul> : <p className="text-sm text-stone-700">No unresolved delivery exceptions.</p>}
            <section className="space-y-3 rounded-xl border bg-white p-3" aria-label="Expired returned parcels">
                <h3 className="font-semibold">Expired returned parcels</h3>
                <form className="flex flex-wrap gap-2" onSubmit={event => {
                    event.preventDefault();
                    setReturnList(null);
                    setReturnPage({query: returnSearch.trim(), cursors: [0]});
                }}>
                    <input type="search" maxLength={50} aria-label="Find returned order" value={returnSearch}
                        onChange={event => setReturnSearch(event.target.value)} placeholder="Order number" className={inputClass} />
                    <button className={buttonClass}>Find returned order</button>
                </form>
                {returnError && <p role="status" className="text-sm">{returnError}</p>}
                {returnList && (returnList.orders.length > 0 ? <ul className="space-y-2">{returnList.orders.map(row =>
                    <li key={row.orderId} className="rounded-lg border p-3">
                        <strong>{row.orderNumber}</strong>
                        {canPrepare && <form className="mt-2 flex flex-wrap gap-2" onSubmit={event => {
                            event.preventDefault();
                            const form = event.currentTarget;
                            const reason = String(new FormData(form).get("reason") ?? "").trim();
                            if (reason) void update(`${endpoint}/orders/${row.orderId}/reprepare`, {reason})
                                .then(saved => {if (saved) form.reset();});
                        }}>
                            <input required name="reason" aria-label={`Fresh preparation reason for ${row.orderNumber}`}
                                maxLength={240} placeholder="Reason for fresh preparation" className={inputClass} />
                            <button disabled={busy} className={buttonClass}>Send back to kitchen</button>
                        </form>}
                    </li>)}</ul> : <p className="text-sm">No expired returns match this search.</p>)}
                {(returnPage.cursors.length > 1 || returnList?.next != null) && <div className="flex flex-wrap gap-2">
                    <button className={buttonClass} disabled={returnPage.cursors.length === 1} onClick={() => {
                        setReturnList(null);
                        setReturnPage(current => ({...current, cursors: current.cursors.slice(0, -1)}));
                    }}>Previous returned orders</button>
                    <button className={buttonClass} disabled={returnList?.next == null} onClick={() => {
                        const next = returnList?.next;
                        if (next == null) return;
                        setReturnList(null);
                        setReturnPage(current => ({...current, cursors: [...current.cursors, next]}));
                    }}>Next returned orders</button>
                </div>}
            </section>
            {eligibleOrders.size > 0 && <form onSubmit={submitBooking} className="space-y-3 rounded-xl border bg-white p-3">
                <h3 className="font-semibold">Partner fallback</h3>
                <p className="text-sm text-stone-700">Record the booking from the partner. If the outcome is unclear, verify it before arranging another pickup.</p>
                <div className="flex flex-wrap gap-2">
                    <select required disabled={busy} value={order} onChange={event => {
                        setOrder(event.target.value);
                        setSelectedAction(null);
                    }} aria-label="Partner booking order" className={inputClass}>
                        <option value="">Choose a delivery</option>
                        {Array.from(eligibleOrders, ([id, number]) => <option key={id} value={id}>{number}</option>)}
                    </select>
                    <select required disabled={busy || !order} value={action} name="state" aria-label="Partner booking status" className={inputClass}
                        onChange={event => setSelectedAction({order, scope: bookingScope, value: event.target.value})}>
                        <option value="">Choose an action</option>
                        {activeBooking?.state === "COLLECTED" ? <>
                            <option value="DELIVERED">Verify partner delivery</option>
                            <option value="RETURNED">Verify parcel returned to branch</option>
                        </> :
                            activeBooking?.state === "CONFIRMED" ? <>
                                <option value="COLLECTED">Verify partner pickup</option>
                                <option value="RELEASED">Partner release verified</option>
                            </> : <>
                                {snapshot.pilotEnabled !== false && <option value="UNCERTAIN">Booking unconfirmed</option>}
                                <option value="CONFIRMED">Partner confirmed</option>
                                {activeBooking && <option value="RELEASED">Partner release verified</option>}
                            </>}
                    </select>
                    {activeBooking?.state !== "COLLECTED" && activeBooking?.state !== "CONFIRMED" &&
                        <input key={`reference:${bookingScope}`} name="reference" aria-label="Partner reference" placeholder={activeBooking?.reference ?? "Partner reference"} maxLength={100} className={inputClass} />}
                    <input key={`reason:${bookingScope}`} required name="reason" aria-label="Partner update reason" placeholder="Describe what you verified" maxLength={240} className={inputClass} />
                    <button disabled={busy || !action} className={buttonClass}>Record partner update</button>
                </div>
                {selectedAction && !action && <p role="status" className="text-sm text-stone-800">
                    The booking changed. Check the current record and choose an action again.
                </p>}
                {activeBooking && <p role="status" className="text-sm text-stone-800">Current record {activeBooking.state.toLowerCase()} {activeBooking.reference ?? ""}</p>}
            </form>}
            {snapshot.audit.length > 0 && <details className="rounded-xl border bg-white p-3 text-sm">
                <summary className="cursor-pointer font-semibold">Recent branch changes</summary>
                <ul className="mt-2 space-y-2">{snapshot.audit.map((event, index) =>
                    <li key={`${event.at}:${index}`}>{event.actor} · {event.action.replaceAll("_", " ").toLowerCase()} · {time.format(new Date(event.at))} IST<p className="text-stone-700">{event.reason}</p></li>)}</ul>
            </details>}
        </>}
    </section>;
}
