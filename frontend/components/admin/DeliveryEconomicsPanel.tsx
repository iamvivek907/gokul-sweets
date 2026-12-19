"use client";

import {useEffect, useState} from "react";
import {businessDateOffset} from "@/lib/businessTime";
import {adminFetch} from "@/services/adminApi";

type DailyReport = {
    branch: {
        orders: number;
        ordersWithCostSnapshot: number;
        cancelledWithCostSnapshot: number;
        missedPromises: number;
        deliveredWithoutTimestamp: number;
        partnerDeliveries: number;
        contributionPerOrder: number | null;
    };
    riders: {
        riderId: number;
        riderName: string;
        jobs: number;
        averageActualMinutes: number;
        averageEstimatedMinutes: number | null;
        jobsPerActiveHour: number | null;
        estimatedNetPerActiveHour: number | null;
    }[];
    estimatedVehicleCostPerKm: number;
};

const currency = new Intl.NumberFormat("en-IN", {style: "currency", currency: "INR"});

export default function DeliveryEconomicsPanel({branchId, authorization}: {
    branchId: number;
    authorization: string;
}) {
    const [date, setDate] = useState(() => businessDateOffset(0));
    const [result, setResult] = useState<{request: string; report?: DailyReport; error?: string}>();
    const [retry, setRetry] = useState(0);
    const request = `${branchId}:${date}:${retry}`;
    const current = result?.request === request ? result : undefined;

    useEffect(() => {
        if (!date) return;
        const controller = new AbortController();
        const query = new URLSearchParams({branchId: String(branchId), date});
        void adminFetch(`/api/admin/delivery-economics/daily?${query}`, authorization, {
            signal: controller.signal,
        }).then(async response => {
            if (response.status === 404) {
                if (!controller.signal.aborted) setResult({request});
                return;
            }
            if (!response.ok) throw new Error();
            const report = await response.json() as DailyReport;
            if (!controller.signal.aborted) setResult({request, report});
        }).catch(() => {
            if (!controller.signal.aborted) setResult({request, error: "Could not load delivery earnings."});
        });
        return () => controller.abort();
    }, [authorization, branchId, date, request]);

    if (current && !current.report && !current.error) return null;
    const report = current?.report;
    const total = report?.branch;
    return <section className="space-y-4 rounded-xl border bg-white p-4" aria-labelledby="delivery-economics">
        <div className="flex flex-wrap items-end justify-between gap-3">
            <h2 id="delivery-economics" className="text-xl font-bold">Delivery earnings</h2>
            <label className="text-sm font-medium">Business date (IST)
                <input className="mt-1 block min-h-11 rounded border px-3" type="date"
                    max={businessDateOffset(0)} value={date} onChange={event => setDate(event.target.value)} />
            </label>
        </div>
        {!date && <p role="status">Choose a business date.</p>}
        {!!date && !current && <p role="status">Loading delivery earnings…</p>}
        {current?.error && <div role="alert">{current.error}{" "}
            <button type="button" className="min-h-11 underline" onClick={() => setRetry(value => value + 1)}>Retry</button>
        </div>}
        {report && total && <>
            <dl className="grid grid-cols-2 gap-3 rounded-lg bg-stone-50 p-3 sm:grid-cols-4">
                <div><dt>Delivery orders</dt><dd className="text-xl font-bold">{total.orders}</dd></div>
                <div><dt>Missed promises</dt><dd className="text-xl font-bold">{total.missedPromises}</dd></div>
                <div><dt>Partner deliveries</dt><dd className="text-xl font-bold">{total.partnerDeliveries}</dd></div>
                <div><dt>Contribution per order</dt><dd className="text-xl font-bold">
                    {total.contributionPerOrder === null ? "Unavailable" : currency.format(total.contributionPerOrder)}
                </dd></div>
            </dl>
            <p className="text-sm">Contribution covers {total.ordersWithCostSnapshot} orders with cost snapshots.
                {total.cancelledWithCostSnapshot > 0 && ` Includes ${total.cancelledWithCostSnapshot} paid cancellations.`}
                {total.deliveredWithoutTimestamp > 0 && ` Delivery time is unavailable for ${total.deliveredWithoutTimestamp} orders.`}
            </p>
            {report.riders.length ? <div className="overflow-x-auto">
                <table className="w-full min-w-[36rem] border-collapse text-left text-sm">
                    <caption className="sr-only">Completed rider trips for the selected business date</caption>
                    <thead><tr className="border-b">
                        {["Rider", "Jobs", "Jobs per active hour", "Estimated net per active hour", "Estimated trip", "Actual trip"]
                            .map(label => <th key={label} scope="col" className="p-2">{label}</th>)}
                    </tr></thead>
                    <tbody>{report.riders.map(rider => <tr key={rider.riderId} className="border-b">
                        <th scope="row" className="p-2">{rider.riderName}</th>
                        <td className="p-2">{rider.jobs}</td>
                        <td className="p-2">{rider.jobsPerActiveHour ?? "Unavailable"}</td>
                        <td className="p-2">{rider.estimatedNetPerActiveHour === null
                            ? "Unavailable" : currency.format(rider.estimatedNetPerActiveHour)}</td>
                        <td className="p-2">{rider.averageEstimatedMinutes === null
                            ? "Unavailable" : `${rider.averageEstimatedMinutes} min`}</td>
                        <td className="p-2">{rider.averageActualMinutes} min</td>
                    </tr>)}</tbody>
                </table>
            </div> : <p>No completed rider trips with recorded pickup and delivery times.</p>}
            <p className="text-sm">Jobs and actual time include manual and planned deliveries. Estimates cover
                planned trips only. Estimated net deducts {currency.format(report.estimatedVehicleCostPerKm)}
                per planned kilometre.</p>
        </>}
    </section>;
}
