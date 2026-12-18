"use client";

import Link from "next/link";
import {useCallback, useEffect, useRef, useState} from "react";
import type {CustomerSession} from "@/components/customer/CustomerIdentityPanel";
import ReorderDialog from "@/components/customer/ReorderDialog";
import type {StorefrontFeatures} from "@/hooks/useStorefrontFeatures";
import {subscribeCustomerIdentityChanges} from "@/lib/customerIdentityEvents";
import {T} from "@/lib/language";
import {apiClient} from "@/services/apiClient";
import type {CustomerOrderResponse} from "@/types/order";

export default function OrderHelpActions({order, features, compact}: {
    order: CustomerOrderResponse; features: StorefrontFeatures; compact: boolean;
}) {
    const [session, setSession] = useState<CustomerSession>();
    const [busy, setBusy] = useState(false);
    const [error, setError] = useState("");
    const controller = useRef<AbortController | null>(null);
    const close = useCallback(() => setSession(undefined), []);

    useEffect(() => {
        const reset = () => { controller.current?.abort(); close(); setBusy(false); setError(""); };
        const unsubscribe = subscribeCustomerIdentityChanges(reset, {revalidateOnResume: false});
        return () => { controller.current?.abort(); unsubscribe(); };
    }, [close]);

    async function reorder() {
        if (controller.current) return;
        const request = new AbortController();
        controller.current = request;
        setBusy(true);
        setError("");
        try {
            const identity = await apiClient<CustomerSession>("/api/customer/identity/me", {
                credentials: "include", signal: AbortSignal.any([request.signal, AbortSignal.timeout(10000)]),
            });
            if (!request.signal.aborted) {
                if (identity.authenticated) setSession(identity);
                else setError("Sign in to reorder.");
            }
        } catch {
            if (!request.signal.aborted) setError("Could not check your sign-in. Try again.");
        } finally {
            controller.current = null;
            if (!request.signal.aborted) setBusy(false);
        }
    }

    const branchId = order.branchId;
    const canReorder = !!branchId && ["PICKED_UP", "DELIVERED"].includes(order.orderStatus);
    const refund = order.paymentStatus === "REFUNDED" ? "Refund confirmed"
        : order.paymentStatus === "REFUND_FAILED" ? "Refund needs staff attention"
        : order.paymentStatus === "REFUND_PENDING" ? "Refund requested" : null;
    const button = "inline-flex min-h-11 items-center rounded-xl border border-[#7a1625] px-4 font-semibold text-[#7a1625]";
    return <section aria-label="Order help" className="space-y-3 rounded-xl border bg-white p-4">
        {refund && <div role="status"><strong><T text={refund} /></strong></div>}
        <div className="flex flex-wrap gap-2">
            <Link className={button} href={`/profile/support?order=${encodeURIComponent(order.orderNumber)}`}><T text="Get help" /></Link>
            {canReorder && <button className={button} type="button" disabled={busy} onClick={() => void reorder()}><T text="Reorder for pickup" /></button>}
            {order.branchPhone && <a className={button} href={`tel:${order.branchPhone.replace(/[^+\d]/g, "")}`}><T text="Call the branch" /></a>}
        </div>
        {error && <p role="alert"><T text={error} />{" "}<Link className="underline" href="/profile"><T text="Profile" /></Link></p>}
        {!!branchId && session && <ReorderDialog order={{orderNumber: order.orderNumber, branchId}}
            phone={session.phone} features={features} compact={compact} onClose={close} />}
    </section>;
}
