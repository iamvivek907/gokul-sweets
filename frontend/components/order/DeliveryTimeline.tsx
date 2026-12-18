import {T} from "@/lib/language";
import {deliveryTimeline} from "@/lib/deliveryTimeline";
import {formatBusinessTimestamp} from "@/lib/businessTime";
import type {CustomerOrderResponse} from "@/types/order";

export default function DeliveryTimeline({order}: {order: CustomerOrderResponse}) {
    if (order.fulfillmentType !== "DELIVERY" || ["CANCELLED", "PAYMENT_FAILED"].includes(order.orderStatus)) return null;
    const steps = deliveryTimeline(order);
    const next = steps.findIndex(step => !step.complete);
    const kitchenDelayed = order.delayReportedAt && order.estimatedReadyAt &&
        ["CONFIRMED", "PREPARING"].includes(order.orderStatus);
    return <section aria-label="Delivery progress" className="space-y-3 rounded-xl border border-[#eadbd2] bg-white p-4 text-stone-900">
        <h2 className="font-semibold text-[#7a1625]"><T text="Delivery progress"/></h2>
        {!!order.deliveryReturnRevision && ["READY_FOR_DELIVERY", "PREPARING"].includes(order.orderStatus) && <p role="status" className="text-sm text-stone-800">
            <T text="Your order was returned to the branch. The branch is arranging the next step."/>
        </p>}
        <ol className="space-y-2">
            {steps.map((step, index) => <li key={step.label} aria-current={index === next ? "step" : undefined}
                className="flex items-center gap-3 text-sm">
                <span aria-hidden="true" className={`grid h-7 w-7 shrink-0 place-items-center rounded-full ${step.complete ? "bg-[#173c39] text-white" : "bg-stone-100 text-stone-700"}`}>
                    {step.complete ? "✓" : "○"}
                </span>
                <span className={step.complete || index === next ? "font-semibold" : ""}><T text={step.label}/></span>
                <span className="sr-only"><T text={step.complete ? "Complete" : "Pending"}/></span>
            </li>)}
        </ol>
        {kitchenDelayed && <p role="status" className="text-sm text-stone-800">
            <T text="Kitchen update"/> · {formatBusinessTimestamp(order.estimatedReadyAt!, {hour:"numeric", minute:"2-digit"})} IST
            {order.delayReason && <> · {order.delayReason}</>}
        </p>}
    </section>;
}
