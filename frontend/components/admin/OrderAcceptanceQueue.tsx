"use client";

import {useEffect, useRef, useState} from "react";
import {adminFetch} from "@/services/adminApi";
import {T} from "@/lib/language";

type Decision = {orderNumber: string; state: string; deadline: string; stage: number; handler: string | null};
type Action = "ACCEPT" | "DECLINE";

const escalation = ["Duty lead", "Backup", "Manager"];
const deadlineFormat = new Intl.DateTimeFormat("en-IN", {
    timeZone: "Asia/Kolkata", hour: "numeric", minute: "2-digit", second: "2-digit", timeZoneName: "short"
});

export default function OrderAcceptanceQueue({branchId, authorization, canAccept, canDecline}: {
    branchId: number; authorization: string; canAccept: boolean; canDecline: boolean
}) {
    const [orders, setOrders] = useState<Decision[]>([]);
    const [reasons, setReasons] = useState<Record<string, string>>({});
    const [busy, setBusy] = useState(false);
    const [feedback, setFeedback] = useState("");
    const current = useRef<AbortController | null>(null);
    const lastWrite = useRef(0);
    const attempts = useRef(new Map<string, {action: Action; reason: string; key: string}>());
    const writeInFlight = useRef(false);

    useEffect(() => {
        const controller = new AbortController();
        current.current = controller;
        let loading = false;
        async function load() {
            if (loading || writeInFlight.current || document.visibilityState !== "visible") return;
            const revision = lastWrite.current;
            loading = true;
            try {
                const response = await adminFetch(`/api/admin/order-acceptance?branchId=${branchId}`, authorization, {
                    signal: AbortSignal.any([controller.signal, AbortSignal.timeout(8000)])
                });
                if (!response.ok) throw new Error("Could not refresh paid order acceptance.");
                const next = await response.json() as Decision[];
                if (!controller.signal.aborted && revision === lastWrite.current) setOrders(next);
            } catch {
                if (!controller.signal.aborted && revision === lastWrite.current)
                    setFeedback("Could not refresh paid order acceptance. Retrying automatically.");
            } finally {
                loading = false;
            }
        }
        void load();
        const refresh = () => {void load();};
        const timer = window.setInterval(refresh, 7000);
        document.addEventListener("visibilitychange", refresh);
        return () => {
            controller.abort();
            window.clearInterval(timer);
            document.removeEventListener("visibilitychange", refresh);
        };
    }, [authorization, branchId]);

    async function decide(order: Decision, action: Action) {
        const controller = current.current;
        if (writeInFlight.current || !controller || controller.signal.aborted) return;
        const reason = action === "DECLINE" ? (reasons[order.orderNumber] ?? "").trim() : "";
        if (action === "DECLINE" && !reason) {
            setFeedback("Enter a reason before declining an order.");
            return;
        }
        const previous = attempts.current.get(order.orderNumber);
        const key = previous?.action === action && previous.reason === reason ? previous.key : crypto.randomUUID();
        attempts.current.set(order.orderNumber, {action, reason, key});
        writeInFlight.current = true;
        lastWrite.current++;
        setBusy(true);
        setFeedback("");
        try {
            const response = await adminFetch(
                `/api/admin/order-acceptance/${encodeURIComponent(order.orderNumber)}/decision`, authorization, {
                    method: "POST",
                    headers: {"Content-Type": "application/json", "Idempotency-Key": key},
                    body: JSON.stringify({action, reason}),
                    signal: AbortSignal.any([controller.signal, AbortSignal.timeout(12000)])
                });
            if (!response.ok) throw new Error("Unable to confirm the decision.");
            const updated = await response.json() as Decision;
            if (controller.signal.aborted) return;
            attempts.current.delete(order.orderNumber);
            setOrders(all => all.map(item => item.orderNumber === updated.orderNumber ? updated : item));
            const submitted = action === "ACCEPT" ? "ACCEPTED" : "DECLINED";
            setFeedback(updated.state === submitted ? "Order decision recorded."
                : "The order changed while you were responding. Check its current status.");
        } catch {
            if (!controller.signal.aborted)
                setFeedback("Decision could not be confirmed. Check the current status before retrying.");
        } finally {
            writeInFlight.current = false;
            if (!controller.signal.aborted) setBusy(false);
        }
    }

    if (!orders.length && !feedback) return null;
    return <section aria-labelledby="acceptance-heading" className="mb-4 rounded-xl border border-amber-300 bg-amber-50 p-4 text-amber-950">
        <h2 id="acceptance-heading" className="font-semibold"><T text="Paid orders awaiting branch acceptance"/></h2>
        <p role="status" className="mt-1 text-sm">{feedback && <T text={feedback}/>}</p>
        <ul className="mt-2 grid gap-3">
            {orders.map(order => <li key={order.orderNumber} className="rounded-lg border border-amber-200 bg-white p-3">
                <p className="font-medium">{order.orderNumber}</p>
                {order.state === "PENDING" ? <>
                    <p className="text-sm"><T text={escalation[order.stage] ?? "Manager"}/> · <T text="Respond by"/> <time dateTime={order.deadline}>{deadlineFormat.format(new Date(order.deadline))}</time></p>
                    <div className="mt-2 flex flex-wrap items-end gap-2">
                        {canAccept && <button disabled={busy} onClick={() => void decide(order, "ACCEPT")} className="min-h-11 rounded-lg bg-[#7a1625] px-4 font-semibold text-white disabled:opacity-60"><T text="Accept"/></button>}
                        {canDecline && <>
                            <label className="grid gap-1 text-sm"><T text="Decline reason"/>
                                <input maxLength={240} value={reasons[order.orderNumber] ?? ""}
                                    onChange={event => setReasons({...reasons, [order.orderNumber]: event.target.value})}
                                    className="min-h-11 rounded-lg border border-amber-700 px-3"/>
                            </label>
                            <button disabled={busy} onClick={() => void decide(order, "DECLINE")} className="min-h-11 rounded-lg border border-[#7a1625] px-4 font-semibold text-[#7a1625] disabled:opacity-60"><T text="Decline"/></button>
                        </>}
                    </div>
                </> : <p className="text-sm"><T text={order.state === "ACCEPTED" ? "Accepted" : order.state === "DECLINED" ? "Declined" : "Decision closed"}/>{order.handler && ` · ${order.handler}`}</p>}
            </li>)}
        </ul>
    </section>;
}
