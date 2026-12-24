"use client";
import CustomerIcon from "@/components/customer/CustomerIcon";
import {T,useTranslation} from "@/lib/language";

import {
    useEffect,
    useId,
    useRef,
    useState
} from "react";

import {
    getActiveBranches
} from "@/services/branchApi";

import {
    useSelectedBranch
} from "@/hooks/useSelectedBranch";
import {useCart} from "@/hooks/useCart";
import {useRouter} from "next/navigation";
import {createPortal} from "react-dom";
import {clearStoredCart, getCartSnapshot} from "@/lib/cartStorage";
import {clearPickupSlot} from "@/lib/checkoutStorage";

import type {
    Branch
} from "@/types/branch";

function StartFreshDialog({branchName, itemCount, onKeep, onConfirm}: {
    branchName: string; itemCount: number; onKeep: () => void; onConfirm: () => void;
}) {
    const translate = useTranslation();
    const dialogId = useId();
    const originalCart = useRef<string | null>(null);
    const [changed, setChanged] = useState(false);
    useEffect(() => {
        const dialog = document.getElementById(dialogId) as HTMLDialogElement | null;
        originalCart.current = getCartSnapshot();
        dialog?.showModal();
        return () => dialog?.close();
    }, [dialogId]);
    return <dialog id={dialogId} aria-labelledby={`${dialogId}-title`} onCancel={onKeep} className="m-auto w-[calc(100vw-2rem)] max-w-md rounded-2xl border border-[#d9e5df] bg-white p-5 text-[#172e2c] shadow-xl backdrop:bg-black/60">
        <h2 id={`${dialogId}-title`} className="text-xl font-bold">Start at {branchName}?</h2>
        <p className="mt-3 text-sm leading-6">Your current cart has {itemCount} {itemCount === 1 ? translate("item") : "items"} from another branch. Switching will clear that cart and open {branchName} with an empty cart. Your placed orders are unaffected.</p>
        {changed && <p role="alert" className="mt-3 text-sm text-red-700">Your cart changed. Close this review and choose the branch again.</p>}
        <div className="mt-5 flex flex-wrap gap-3">
            <button type="button" onClick={onKeep} className="min-h-11 rounded-xl border px-4 font-semibold">Keep my cart</button>
            <button type="button" disabled={changed} onClick={() => originalCart.current === getCartSnapshot() ? onConfirm() : setChanged(true)} className="min-h-11 rounded-xl bg-[#143936] px-4 font-semibold text-white disabled:opacity-50">Clear cart and switch</button>
        </div>
    </dialog>;
}


export default function BranchSelector({compact = false, locationControl = false, cardBranch, destination = "menu", actionLabel, locationLabel = "PICKUP BRANCH"}: {locationLabel?: string; compact?: boolean; locationControl?: boolean; cardBranch?: Branch; destination?: "menu" | "branchHome" | "occasions" | "stay"; actionLabel?: string}) {
    const translate = useTranslation();
    const router = useRouter();
    const uniqueId = useId();
    const popoverId = compact || locationControl || cardBranch ? `branch-selector-${uniqueId.replaceAll(":", "")}` : "branch-selector-popover";

    const {
        branch,
        selectBranch
    } =
        useSelectedBranch();
    const cart = useCart();
    const [proposedBranch, setProposedBranch] = useState<Branch | null>(null);


    const [
        branches,
        setBranches
    ] =
        useState<Branch[]>(
            []
        );


    const [
        loading,
        setLoading
    ] =
        useState(true);


    const [
        error,
        setError
    ] =
        useState<
            string | null
        >(null);


    const [
        reloadKey,
        setReloadKey
    ] =
        useState(0);


    useEffect(() => {
        if (cardBranch) return;

        const controller =
            new AbortController();


        async function loadBranches() {

            try {

                const result =
                    await getActiveBranches(
                        controller.signal
                    );


                if (
                    controller.signal.aborted
                ) {
                    return;
                }


                const activeBranches =
                    result.filter(
                        item =>
                            item.active
                            !== false
                    );


                setBranches(
                    activeBranches
                );


                setError(
                    null
                );


                setLoading(
                    false
                );

            } catch (exception) {

                if (
                    controller.signal.aborted
                ) {
                    return;
                }


                console.error(
                    "Unable to load branches:",
                    exception
                );


                setError(
                    exception instanceof Error
                        ? exception.message
                        : "Unable to load branches."
                );


                setLoading(
                    false
                );
            }
        }


        void loadBranches();


        return () => {
            controller.abort();
        };

    }, [
        reloadKey, cardBranch
    ]);


    function handleSelectBranch(
        selectedBranch: Branch
    ) {

        if (!cart.isEmpty && cart.branchId !== selectedBranch.id) {
            setProposedBranch(selectedBranch);
            closePopover();
            return;
        }

        selectBranch(
            selectedBranch
        );

        closePopover();
        navigateAfterSelection(selectedBranch);
    }

    function navigateAfterSelection(selectedBranch: Branch) {
        if (destination === "stay") return;
        const href = destination === "branchHome" ? `/branches/${selectedBranch.id}`
            : destination === "occasions" ? "/occasions" : "/menu";
        router.push(href);
    }

    function closePopover() {


        const popover =
            document.getElementById(
                popoverId
            );


        if (
            popover
            &&
            "hidePopover" in popover
        ) {

            (
                popover as HTMLElement & {
                    hidePopover: () => void;
                }
            ).hidePopover();
        }
    }

    function confirmSwitch() {
        if (!proposedBranch) return;
        clearStoredCart();
        clearPickupSlot();
        selectBranch(proposedBranch);
        setProposedBranch(null);
        closePopover();
        navigateAfterSelection(proposedBranch);
    }


    function retryBranches() {

        setLoading(
            true
        );


        setError(
            null
        );


        setReloadKey(
            current =>
                current + 1
        );
    }


    return (
        <div>

            {proposedBranch && createPortal(<StartFreshDialog branchName={proposedBranch.name} itemCount={cart.itemCount}
                onKeep={() => setProposedBranch(null)} onConfirm={confirmSwitch} />, document.body)}

            {cardBranch ? <button data-ordering-target={destination === "occasions" ? undefined : "branch"} type="button" disabled={cardBranch.operational===false} className="gokul-branch-card-action"
                aria-label={cardBranch.operational===false?`${cardBranch.name} · ${translate("Currently not operational")}`:actionLabel ? `${translate(actionLabel)} · ${cardBranch.name}` : destination === "occasions" ? `${translate("Explore this branch")} · ${translate("Bulk order")} · ${cardBranch.name}` : destination === "branchHome" ? `Explore ${cardBranch.name}` : `Explore ${cardBranch.name} menu and pickup choices`}
                onClick={() => handleSelectBranch(cardBranch)}>
                <span className="gokul-branch-card-action-label">{cardBranch.operational===false?<T text="Currently not operational"/>:actionLabel ? <T text={actionLabel}/> : destination === "occasions" ? <><span className="desktop-celebration-label"><T text="Explore this branch" /></span><span className="mobile-celebration-label"><T text="Bulk order" /></span></> : <T text="Explore this branch" />}</span>
            </button> : <button
                type="button"
                data-ordering-target="branch"
                popoverTarget={popoverId}
                className={locationControl ? "gokul-location-control" : compact ? "min-h-11 font-semibold text-[#7a1625] underline" : `
                    w-full
                    rounded-2xl
                    border
                    border-[#eadfd6]
                    bg-white
                    p-4
                    text-left
                    shadow-sm
                    transition
                    active:scale-[0.99]
                `}
            >

                {locationControl ? <>
                    <span className="gokul-location-pin" aria-hidden="true"><CustomerIcon kind="pin"/></span>
                    <span className="gokul-location-name"><small><T text={locationLabel} /></small><strong>{branch?.name ?? "Choose branch"}</strong></span>
                    <span className="gokul-location-chevron" aria-hidden="true">⌄</span>
                </> : compact ? translate("Change branch") : <>

                <div
                    className="
                        flex
                        items-start
                        justify-between
                        gap-4
                    "
                >

                    <div>

                        <p
                            className="
                                text-xs
                                font-medium
                                text-[#756763]
                            "
                        >
                            <T text="Pickup from" /></p>


                        <p
                            className="
                                mt-1
                                text-base
                                font-bold
                                text-[#241715]
                            "
                        >
                            {
                                branch
                                    ? branch.name
                                    : "Select a branch"
                            }
                        </p>


                        <p
                            className="
                                mt-1
                                text-sm
                                text-[#756763]
                            "
                        >
                            {
                                branch?.address
                                ??
                                "Choose your nearest pickup location"
                            }
                        </p>

                    </div>


                    <span
                        className="
                            text-sm
                            font-semibold
                            text-[#7a1625]
                        "
                    >
                        {
                            branch
                                ? translate("Change")
                                : "Select"
                        }
                    </span>

                </div>

                </>}
            </button>}


            <div
                id={popoverId}
                popover="auto"
                className="
                    fixed
                    inset-0
                    m-auto
                    h-fit
                    max-h-[calc(100dvh-2rem)]
                    w-[calc(100vw-2rem)]
                    max-w-md
                    overflow-y-auto
                    rounded-3xl
                    border
                    border-[#eadfd6]
                    bg-white
                    p-5
                    shadow-xl
                    backdrop:bg-black/40
                "
            >

                <div
                    className="
                        mb-5
                    "
                >

                    <p
                        className="
                            text-xs
                            font-semibold
                            uppercase
                            tracking-wide
                            text-[#c88a20]
                        "
                    >
                        Pickup location
                    </p>


                    <h2
                        className="
                            mt-1
                            text-xl
                            font-bold
                            text-[#241715]
                        "
                    >
                        <T text="Select Branch" /></h2>

                </div>


                {loading && (

                    <div
                        className="
                            space-y-3
                        "
                    >

                        {[1, 2, 3].map(
                            item => (

                                <div
                                    key={item}
                                    className="
                                        h-20
                                        animate-pulse
                                        rounded-2xl
                                        bg-[#f4e9df]
                                    "
                                />

                            )
                        )}

                    </div>

                )}


                {!loading
                    &&
                    error
                    && (

                        <div
                            className="
                                rounded-2xl
                                bg-[#fff4e5]
                                p-4
                                text-center
                            "
                        >

                            <p
                                className="
                                    text-sm
                                    text-[#7a1625]
                                "
                            >
                                {error}
                            </p>


                            <button
                                type="button"
                                onClick={
                                    retryBranches
                                }
                                className="
                                    mt-4
                                    rounded-xl
                                    bg-[#7a1625]
                                    px-4
                                    py-2
                                    text-sm
                                    font-semibold
                                    text-white!
                                "
                            >
                                <T text="Try again" /></button>

                        </div>

                    )}


                {!loading
                    &&
                    !error
                    &&
                    branches.length === 0
                    && (

                        <div
                            className="
                                rounded-2xl
                                bg-[#fff4e5]
                                p-5
                                text-center
                            "
                        >

                            <p
                                className="
                                    font-semibold
                                    text-[#241715]
                                "
                            >
                                No branches available
                            </p>


                            <p
                                className="
                                    mt-1
                                    text-sm
                                    text-[#756763]
                                "
                            >
                                Please try again later.
                            </p>

                        </div>

                    )}


                {!loading
                    &&
                    !error
                    &&
                    branches.length > 0
                    && (

                        <div
                            className="
                                space-y-3
                            "
                        >

                            {branches.map(
                                item => {

                                    const selected =
                                        branch?.id
                                        === item.id;


                                    return (
                                        <button
                                            key={
                                                item.id
                                            }
                                            type="button"
                                            disabled={item.operational===false}
                                            onClick={() =>
                                                handleSelectBranch(
                                                    item
                                                )
                                            }
                                            className={`
                                                w-full
                                                rounded-2xl
                                                border
                                                p-4
                                                text-left
                                                transition
                                                active:scale-[0.99]

                                                ${
                                                    selected
                                                        ? "border-[#7a1625] bg-[#fff4e5]"
                                                        : "border-[#eadfd6] bg-white"
                                                }
                                            `}
                                        >

                                            <div
                                                className="
                                                    flex
                                                    items-center
                                                    justify-between
                                                    gap-4
                                                "
                                            >

                                                <div>

                                                    <p
                                                        className="
                                                            font-bold
                                                            text-[#241715]
                                                        "
                                                    >
                                                        {
                                                            item.name
                                                        }
                                                        {item.operational===false&&<span className="mt-1 block text-xs font-semibold"><T text="Currently not operational"/></span>}
                                                    </p>


                                                    {
                                                        item.address
                                                        && (

                                                            <p
                                                                className="
                                                                    mt-1
                                                                    text-sm
                                                                    text-[#756763]
                                                                "
                                                            >
                                                                {
                                                                    item.address
                                                                }
                                                            </p>

                                                        )
                                                    }

                                                </div>


                                                {selected && (

                                                    <span
                                                        className="
                                                            font-bold
                                                            text-[#7a1625]
                                                        "
                                                    >
                                                        ✓
                                                    </span>

                                                )}

                                            </div>

                                        </button>
                                    );
                                }
                            )}

                        </div>

                    )}

            </div>

        </div>
    );
}
