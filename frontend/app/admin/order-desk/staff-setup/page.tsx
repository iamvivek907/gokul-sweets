"use client";

import Link from "next/link";
import {useState} from "react";
import NativeStaffDevices from "@/components/admin/NativeStaffDevices";
import {useAdminAuth} from "@/contexts/AdminAuthContext";
import {useAdminBranchOptions} from "@/hooks/useAdminBranchOptions";
import {preferredAdminBranchId, rememberAdminBranchId} from "@/lib/adminBranchSelection";

export default function StaffPhoneSetupPage() {
    const {ready, profile, authorization, hasPermission} = useAdminAuth();
    const {branches, error, retry} = useAdminBranchOptions(profile, authorization);
    const [branchId, setBranchId] = useState<number | null>(null);
    const [step, setStep] = useState(1);
    if (!ready) return <p role="status">Loading staff access…</p>;
    if (!profile || !authorization || !hasPermission("ORDER_VIEW")) return <p>Staff setup access is unavailable.</p>;
    const branch = preferredAdminBranchId(profile.staffId, branches, branchId);
    return <main className="mx-auto max-w-2xl space-y-5 px-4 py-6">
        <Link href="/admin/order-desk" className="font-semibold underline">Back to Order Desk</Link>
        <header><p className="text-sm font-semibold text-[#7a1625]">Step {step} of 3</p>
            <h1 className="text-3xl font-bold">Set up a Staff phone</h1></header>
        {step === 1 && <section className="space-y-4 rounded-xl border bg-white p-5">
            <h2 className="text-xl font-bold">Check the staff account</h2>
            <p>Sign in here with the Staff web account for the phone you are setting up.</p>
            {hasPermission("STAFF_MANAGE") && <Link href="/admin/staff" className="block font-semibold underline">Create or manage staff accounts</Link>}
            <label className="block">Assigned branch
                <select value={branch ?? ""} className="mt-1 block min-h-11 w-full rounded-lg border px-3" onChange={event => {
                    const next = Number(event.target.value); setBranchId(next); rememberAdminBranchId(profile.staffId, next);
                }}>{branches.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}</select>
            </label>
            {error && <p role="alert">{error} <button type="button" onClick={retry}>Retry</button></p>}
            <button type="button" disabled={!branch} onClick={() => setStep(2)}
                className="min-h-11 rounded-lg bg-[#7a1625] px-4 font-semibold text-white disabled:opacity-50">Continue to approval</button>
        </section>}
        {step === 2 && branch && <>
            <NativeStaffDevices key={`device:${profile.staffId}:${branch}`} branchId={branch} authorization={authorization}
                canManage={hasPermission("BRANCH_MANAGE") || profile.roleName === "MANAGER"} />
            <button type="button" onClick={() => setStep(3)} className="min-h-11 rounded-lg bg-[#7a1625] px-4 font-semibold text-white">Continue to phone sign-in</button>
        </>}
        {step === 3 && <section className="space-y-4 rounded-xl border bg-white p-5">
            <h2 className="text-xl font-bold">Sign in on the phone</h2>
            <p>Install Gokul Staff and enter the approved username and device password. Then allow notifications from Profile.</p>
            <Link href="/downloads/apps" className="block font-semibold underline">Download Gokul Staff</Link>
        </section>}
        {step > 1 && <button type="button" onClick={() => setStep(current => current - 1)} className="min-h-11 rounded-lg border px-4">Back one step</button>}
    </main>;
}
