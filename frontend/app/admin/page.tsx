"use client";

import {useStorefrontFeatures} from "@/hooks/useStorefrontFeatures";
import OperationsToday from "@/components/admin/OperationsToday";
import Link
    from "next/link";

import {
    useAdminAuth
} from "@/contexts/AdminAuthContext";


interface DashboardAction {

    title: string;

    description: string;

    href: string;

    permissions?: string[];

    ownerOnly?: boolean;
}


const dashboardActions:
    DashboardAction[] = [

    {
        title:
            "Order desk",

        description:
            "View incoming paid orders and manage preparation and pickup status.",

        href:
            "/admin/order-desk",

        permissions: [
            "ORDER_VIEW",
            "ORDER_START_PREPARATION",
            "ORDER_MARK_READY",
            "ORDER_MARK_PICKED_UP",
            "ORDER_CANCEL"
        ]
    },

    {
        title:
            "Menu",

        description:
            "Manage menu availability, branch pricing and Excel menu imports.",

        href:
            "/admin/menu",

        permissions: [
            "MENU_MANAGE"
        ]
    },

    {
        title:
            "Branches",

        description:
            "Create and manage Gokul Sweets branches.",

        href:
            "/admin/branches",

        permissions: [
            "BRANCH_MANAGE"
        ]
    },

    {
        title:
            "Staff",

        description:
            "Add staff, assign roles and control branch access.",

        href:
            "/admin/staff",

        permissions: [
            "STAFF_MANAGE"
        ]
    },

    {
        title:
            "Reports",

        description:
            "Review sales, orders, payments and operational reports.",

        href:
            "/admin/reports",

        permissions: [
            "REPORT_VIEW"
        ]
    },

    {
        title:
            "Customers",

        description:
            "View customer details and order history.",

        href:
            "/admin/customers",

        ownerOnly:
            true
    },

    {
        title:
            "Offers & Notifications",

        description:
            "Create customer offers and notification campaigns.",

        href:
            "/admin/notifications",

        ownerOnly:
            true
    }
];


export default function AdminDashboardPage() {

    const {
        profile,
        hasAnyPermission
    } =
        useAdminAuth();


    function canSee(
        action: DashboardAction
    ) {

        if (!profile) {

            return false;
        }


        if (
            profile.roleName
            === "OWNER_ADMIN"
        ) {

            return true;
        }


        if (
            action.ownerOnly
        ) {

            return false;
        }


        if (
            !action.permissions
            ||
            action.permissions.length
                === 0
        ) {

            return true;
        }


        return hasAnyPermission(
            action.permissions
        );
    }


    const features = useStorefrontFeatures();
    const visibleActions =
        dashboardActions
            .filter(
                canSee
            );


    const deliveryVisible = !!features?.deliveryLocalityCheck && canSee({title:"Delivery",description:"",href:"",permissions:["ORDER_VIEW"]});
    const orderDesk = visibleActions.find(action=>action.href==="/admin/order-desk");
    return <main className="mx-auto max-w-7xl space-y-5 px-4 py-5 text-[#173a37] sm:px-6">
        <header className="grid gap-3 sm:flex sm:items-center sm:justify-between">
            <div className="min-w-0"><h1 className="break-words text-2xl font-bold">Operations</h1><p className="mt-1 text-sm text-[#526762]">{profile?.fullName || profile?.username || "Team"}</p></div>
            {orderDesk && <Link href={orderDesk.href} className="inline-flex min-h-11 items-center justify-center rounded-lg gokul-admin-primary bg-[#143936] px-4 font-semibold text-white">Open order desk</Link>}
        </header>
        <OperationsToday key={profile?.staffId} />
        {deliveryVisible && <section aria-label="Delivery operations" className="rounded-xl border border-[#d9e5df] bg-white p-4">
            <h2 className="text-lg font-bold">Delivery operations</h2><p className="mt-1 text-sm text-[#526762]">Run daily deliveries separately from permanent coverage and rider settings.</p>
            <div className="mt-3 grid gap-2 sm:grid-cols-2">
                <Link href="/admin/delivery-dispatch" className="flex min-h-11 items-center justify-between gap-2 rounded-lg gokul-admin-primary bg-[#143936] px-4 font-semibold text-white">Live dispatch <span aria-hidden="true">→</span></Link>
                {canSee({title:"Setup",description:"",href:"",permissions:["BRANCH_MANAGE"]}) && <Link href="/admin/delivery-dispatch/setup" className="flex min-h-11 items-center justify-between gap-2 rounded-lg border border-[#526762] px-4 font-semibold">Coverage, schedules & riders <span aria-hidden="true">→</span></Link>}
            </div>
        </section>}
        <section aria-label="Quick access"><h2 className="mb-4 text-xl font-bold">Quick access</h2><div className="grid grid-cols-1 gap-3 min-[360px]:grid-cols-2 lg:grid-cols-3">{visibleActions.filter(action=>action.href!==orderDesk?.href).map(action=><Link key={action.href} href={action.href} className="min-w-0 rounded-xl border border-[#d9e5df] bg-white p-4 transition hover:border-[#143936] focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[#143936]"><h3 className="break-words font-bold">{action.title} →</h3><p className="mt-2 text-sm text-[#526762]">{action.description}</p></Link>)}</div></section>
    </main>;
}
