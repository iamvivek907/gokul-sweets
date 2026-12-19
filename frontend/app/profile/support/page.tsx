import {Suspense} from "react";
import AppShell from "@/components/layout/AppShell";
import CustomerSupport from "@/components/customer/CustomerSupport";

export default function SupportPage() {
    return <AppShell>
        <Suspense fallback={<p role="status" className="p-6">Loading support…</p>}>
            <CustomerSupport />
        </Suspense>
    </AppShell>;
}
