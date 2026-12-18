"use client";

import {useEffect, useState} from "react";
import {useAdminAuth} from "@/contexts/AdminAuthContext";
import {adminFetch} from "@/services/adminApi";

export default function SupportPendingBadge() {
    const {authorization, profile} = useAdminAuth();
    const [snapshot, setSnapshot] = useState<{staffId: number; count: number}>();
    const staffId = profile?.staffId;

    useEffect(() => {
        if (!authorization || !staffId) return;
        let request: AbortController | undefined;
        function refresh() {
            if (document.hidden) return;
            request?.abort();
            const next = new AbortController();
            request = next;
            void adminFetch("/api/admin/support/pending", authorization!, {
                signal: AbortSignal.any([next.signal, AbortSignal.timeout(8000)]),
            }).then(async result => {
                const count = result.ok ? (await result.json() as {count: number}).count : 0;
                if (!next.signal.aborted) setSnapshot({staffId: staffId!, count});
            }).catch(() => {/* The next refresh can recover from a temporary connection issue. */});
        }
        refresh();
        const timer = window.setInterval(refresh, 30000);
        document.addEventListener("visibilitychange", refresh);
        return () => {
            request?.abort();
            window.clearInterval(timer);
            document.removeEventListener("visibilitychange", refresh);
        };
    }, [authorization, staffId]);

    const count = snapshot?.staffId === staffId ? snapshot?.count ?? 0 : 0;
    return <span aria-live="polite" className="ml-auto">
        {count > 0 && <span aria-label={`${count} assigned cases waiting for you`}
            className="rounded-full bg-[#7a1625] px-2 py-1 text-xs font-bold text-white">{count}</span>}
    </span>;
}
