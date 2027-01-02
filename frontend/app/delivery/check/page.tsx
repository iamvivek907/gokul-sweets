"use client";
import {chooseLiveDeliveryWindow, chooseDeliveryWindow, deliverySchedulingDays, arrivalPreferenceIsFuture, formatArrivalWindow, suggestedDeliveryTime, displayedDeliveryArrival, deliveryRecoveryRequired, deliveryWindowDeadline, deliveryWindowIsFuture, deliveryPriceRejection, rebindDeliveryPreference, type DeliveryPriceStatus} from "@/lib/deliveryArrival";
import {isPendingOrderCurrent} from "@/lib/pendingOrderStorage";

import DeliveryMap from "@/components/location/DeliveryMap";
import FulfillmentNavigation from "@/components/checkout/FulfillmentNavigation";
import {checkoutIdentityGeneration,verifiedCheckoutScope} from "@/lib/checkoutAccount";
import CheckoutRecoveryAction from "@/components/checkout/CheckoutRecoveryAction";
import {claimCheckout, releaseCheckout} from "@/lib/checkoutClaim";
import {checkoutConflict} from "@/lib/checkoutFulfillment";
import {T} from "@/lib/language";


import Link from "next/link";
import Image from "next/image";
import {Suspense, useCallback, useEffect, useRef, useState, type FormEvent} from "react";
import {useRouter, useSearchParams} from "next/navigation";
import {modernDeliveryEnabled, savedDeliveryPoint} from "@/lib/storefrontFulfilment";
import {getDeliveryLocationDraft, setDeliveryLocationDraft, verifiedGuestDeliveryDraft} from "@/lib/deliveryLocationDraft";
import {flushSync} from "react-dom";
import CustomerIdentityPanel, {type CustomerSession} from "@/components/customer/CustomerIdentityPanel";
import {notifyCustomerIdentityChanged, subscribeCustomerIdentityChanges} from "@/lib/customerIdentityEvents";
import {verifiedCheckoutContact} from "@/lib/checkoutIdentity";
import AppShell from "@/components/layout/AppShell";
import {useStorefrontConfiguration} from "@/hooks/useStorefrontFeatures";
import {useCart} from "@/hooks/useCart";
import {useSelectedBranch} from "@/hooks/useSelectedBranch";
import {getActiveBranches, getBranch} from "@/services/branchApi";
import type {Branch} from "@/types/branch";
import {apiClient, ApiError} from "@/services/apiClient";
import {readDeliveryAvailability} from "@/services/deliveryAvailabilityRead";
import {prospectiveDeliveryCart} from "@/lib/deliveryCartChange";
import {createCartFingerprint} from "@/lib/cartFingerprint";
import {getStoredBranchSnapshot, parseStoredBranch, saveBranch} from "@/lib/branchStorage";
import {getCartSnapshot,getCartRevision,ensureCartRevision, parseCart, saveCart} from "@/lib/cartStorage";
import {addOrderToHistory} from "@/lib/orderHistoryStorage";
import {savePendingOrder} from "@/lib/pendingOrderStorage";
import {businessDateOffset, parseBusinessTimestamp} from "@/lib/businessTime";
import {abandonDeliveryOrder, createDeliveryOrder, previewDeliveryPrice, recoverDeliveryOrder, retireDeliveryOrder, type CreatedDeliveryOrder, type DeliveryAcceptedQuote,
    type DeliveryCartCheck, type DeliveryOrderDraft} from "@/services/deliveryCheckoutApi";
import {clearDeliveryCheckoutAttempt, deliveryAccountScope, deliveryDraftDigest, readDeliveryCheckoutAttempt,
    saveDeliveryCheckoutAttempt, type DeliveryCheckoutAttempt} from "@/lib/deliveryCheckoutAttempt";
import styles from "./page.module.css";

type SavedAddress = {id: number; label: string; addressLine: string; locality: string; postalCode: string;
    latitude?: number | null; longitude?: number | null};
function writeAddressPin(address: SavedAddress, point: {latitude: number; longitude: number}, expectedCheckoutScope: string) {
    return apiClient<void>(`/api/customer/identity/account/addresses/${address.id}/pin`, {
        method: "PUT", credentials: "include", signal: AbortSignal.timeout(8000),
        body: JSON.stringify({...point, addressLine: address.addressLine,
            locality: address.locality, postalCode: address.postalCode, expectedCheckoutScope}),
    });
}


type DeliverySession = CustomerSession & {addresses?: SavedAddress[]};
type LocationState = "idle" | "locating" | "received" | "unavailable";
type Coverage = {configuredAreas: {branchId: number; branchName: string}[]; orderable: boolean; notice: string};
type CapacityCheckRequest = Omit<DeliveryCartCheck, "latitude" | "longitude"> & {
    latitude: number | null;
    longitude: number | null;
};
type Quote = {provisionalWindows: import("@/lib/deliveryArrival").ArrivalWindow[];
    orderable: boolean; notice: string; unavailableProductIds?: number[]; coverageStatus?: string;
    road?: {branchName: string; minimum: number; fee?: number};
    priceEstimate?: {subtotal: number; deliveryFee: number} | null;
    priceStatus?: DeliveryPriceStatus | null;
    paymentDeadlines?: Record<string,string>;
    pickup?: {branchId: number; branchName: string; openingTime?: string; closingTime?: string}};
type LocationAvailability = {covered: boolean; availableNow: boolean; menuCheckRequired?: boolean; reason?: "PAUSED" | "CLOSED" | "PRICING_UNAVAILABLE" | "ZONE_SETUP_REQUIRED" | "PIN_UNREACHABLE" | "TRANSIT_LIMIT"; branch?: Branch};
type DeliveryOption = {branchId: number; branchName: string; window: Quote["provisionalWindows"][number];
    deliveryFee: number; minimum: number};

export default function DeliveryCheckPage() {
    return <Suspense fallback={<p role="status">Loading delivery…</p>}><DeliveryStage /></Suspense>;
}

function DeliveryStage() {
    const search = useSearchParams();
    return <DeliveryFlow key={search.get("location") === "1" ? "location" : search.get("schedule") === "1" ? "schedule" : "checkout"}/>;
}

function DeliveryFlow() {
    const search = useSearchParams();
    const locationOnly = search.get("location") === "1";
    const scheduleOnly = !locationOnly && search.get("schedule") === "1";
    const browseHref = search.get("from") === "home" ? "/" : search.get("from") === "checkout" ? "/delivery/check" : "/menu";
    // Restore the browse draft once, unless the customer has already chosen how to locate.
    const locationRestoreHandled = useRef(false);
    // A saved or previously completed address is associated with its confirmed point.
    // Initial address entry after placing a new pin does not require a second confirmation.
    const confirmedAddress = useRef<Partial<{addressLine: string; locality: string; postalCode: string}> | null>(null);
    const gpsRequest = useRef(0);
    const dateForm = useRef<HTMLFormElement>(null);
    const [locationConfirmed, setLocationConfirmed] = useState(false);
    const {features, error, retry} = useStorefrontConfiguration();
    const [locality, setLocality] = useState("");
    const [mapOpenOverride, setMapOpen] = useState<boolean | null>(null);
    const mapOpen = mapOpenOverride ?? (locationOnly && !!features && !modernDeliveryEnabled(features));
    const [addressLabel, setAddressLabel] = useState("");
    const [detailsOpen, setDetailsOpen] = useState(false);
    const [savedId, setSavedId] = useState<number | null>(null);
    const [editSavedDetails, setEditSavedDetails] = useState(false);
    const [pinFeedback, setPinFeedback] = useState("");
    const [savingPin, setSavingPin] = useState(false);
    const [locationSaveFailure, setLocationSaveFailure] = useState<number | null>(null);
    const savingAddress = useRef(false);
    const [postalCode, setPostalCode] = useState("");
    const [serviceDate, setServiceDate] = useState("");
    const [arrivalClock, setArrivalClock] = useState(0);
    const [quoteRefresh, setQuoteRefresh] = useState(0);
    const [arrivalTime, setArrivalTime] = useState("");
    const [pinRevision, setPinRevision] = useState(0);
    const lastAutoQuoteKey = useRef("");
    const [pending, setPending] = useState(false);
    const [quote, setQuote] = useState<Quote | null>(null);
    const [asapBrowseOffered, setAsapBrowseOffered] = useState(false);
    const [alternative, setAlternative] = useState<{option: DeliveryOption; request: CapacityCheckRequest; fingerprint: string}>();
    const [switching, setSwitching] = useState(false);
    const [message, setMessage] = useState("");
    const [locationState, setLocationState] = useState<LocationState>("idle");
    const [gpsAccuracy, setGpsAccuracy] = useState<number | null>(null);
    const [devicePoint, setDevicePoint] = useState<{latitude: number; longitude: number} | null>(null);
    const [visibleMapPin, setVisibleMapPin] = useState<{latitude: number; longitude: number} | null>(null);
    const reportVisiblePin = useCallback((point: {latitude:number;longitude:number} | null) => {
        setVisibleMapPin(previous => previous?.latitude === point?.latitude && previous?.longitude === point?.longitude ? previous : point);
    }, []);
    const canConfirmPin = !!devicePoint && visibleMapPin?.latitude === devicePoint.latitude
        && visibleMapPin?.longitude === devicePoint.longitude;
    // A newly obtained point is not usable for delivery until the customer confirms it on the map.
    const [unconfirmedPin, setPinNeedsConfirmation] = useState(false);
    const pinNeedsConfirmation = !!features?.deliveryAddressBoundaries && unconfirmedPin;
    const [checked, setChecked] = useState<{request: DeliveryCartCheck; fingerprint: string} | null>(null);
    const [selectedWindowId, setSelectedWindowId] = useState<number | null>(null);
    const [addressLine, setAddressLine] = useState("");
    const [guestAllowed, setGuestAllowed] = useState(false);
    const [identity, setIdentity] = useState<CustomerSession | null>(null);
    const [identityRevision, setIdentityRevision] = useState(0);
    // A quote can require a fresh private session without invalidating the public quote itself.
    const [quoteIdentityRevision, setQuoteIdentityRevision] = useState(0);
    const [identityChecked, setIdentityChecked] = useState(false);
    const [recheckingAccount, setRecheckingAccount] = useState(false);
    const [customerName, setCustomerName] = useState("");
    const [customerPhone, setCustomerPhone] = useState("");
    const [accepted, setAccepted] = useState<{quote: DeliveryAcceptedQuote; draft: DeliveryOrderDraft; fingerprint: string} | null>(null);
    const [checkoutPending, setCheckoutPending] = useState(false);
    const [contactEditing, setContactEditing] = useState(false);
    const autoPriceKey = useRef("");
    const [priceRetry, setPriceRetry] = useState(0);
    const [locationAvailability, setLocationAvailability] = useState<LocationAvailability | null>(null);
    const checkoutBusy = useRef(false);
    // The ref closes the gap before React commits the pending-state render.
    const cartEditBusy = useRef(false);
    const [cartEditPending,setCartEditPending]=useState(false);
    const [checkoutMessage, setCheckoutMessage] = useState("");
    const checkoutAttempt = useRef<DeliveryCheckoutAttempt | null>(null);
    const [recovery, setRecovery] = useState<DeliveryCheckoutAttempt | null>(null);
    const [verificationAttemptKey, setVerificationAttemptKey] = useState<string | null>(null);
    const recoveryNeedsIdentity = recovery != null && recovery.idempotencyKey === verificationAttemptKey;
    const [recoveryMessage, setRecoveryMessage] = useState("");
    const observedPhone = useRef<string | undefined | null>(null);
    const [currentAddressOwner, setCurrentAddressOwner] = useState<string | undefined>();
    const verifiedAccountScope = useRef<string | null>(null);
    const quoteIdentityCheck = useRef<{generation: number; scope: string | null} | null>(null);
    const identityGeneration = useRef(0);
    const revision = useRef(0);
    const leftPage = useRef(false);
    const pageSuspensionCount = useRef(0);
    const recheckOnForeground = useRef(false);
    const verificationBusy = useRef(false);
    const deferredVerificationRefresh = useRef(false);
    const reportVerificationBusy = useCallback((busy: boolean) => {
        verificationBusy.current = busy;
        if (!busy && deferredVerificationRefresh.current && document.visibilityState === "visible") {
            deferredVerificationRefresh.current = false;
            setIdentityRevision(value => value + 1);
        }
    }, []);
    const router = useRouter();
    const cart = useCart();
    const {branch} = useSelectedBranch();
    const [addressBook, setAddressBook] = useState<{owner: string; addresses: SavedAddress[]} | null>(null);
    const savedAddresses = addressBook && addressBook.owner === currentAddressOwner && !recheckingAccount
        ? addressBook.addresses : [];
    const [savedAddressError, setSavedAddressError] = useState("");
    const [addressRetry, setAddressRetry] = useState(0);
    const activeCartKey = JSON.stringify([branch?.id, cart.branchId, createCartFingerprint(cart.items), !!cart.meals?.length]);
    const cartContext = useRef(activeCartKey);
    const lastCapacityCheck = useRef<{request: CapacityCheckRequest; fingerprint: string} | null>(null);
    const areaRequest = useRef<AbortController | null>(null);
    const selectedSavedAddress = useRef(false);

    const forgetAreaRequest = useCallback(() => {
        areaRequest.current?.abort();
        areaRequest.current = null;
        lastCapacityCheck.current = null;
        setPending(false);
    }, []);

    const invalidateArea = useCallback(() => {
        forgetAreaRequest();
        setLocationAvailability(null);
        autoPriceKey.current = "";
        revision.current++;
        setLocationSaveFailure(null);
        setQuote(null); setAsapBrowseOffered(false); setChecked(null); setSelectedWindowId(null); setAccepted(null);
        setCheckoutMessage(""); checkoutAttempt.current = null;
    }, [forgetAreaRequest]);

    const clearCustomerAddress = useCallback(() => {
        gpsRequest.current++;
        selectedSavedAddress.current = false;
        confirmedAddress.current = null;
        invalidateArea();
        setAddressLine(""); setLocality(""); setPostalCode(""); setMapOpen(null);
        setLocationConfirmed(false);
        setDevicePoint(null); setLocationState("idle"); setGpsAccuracy(null); setPinNeedsConfirmation(false);
        setSavedId(null); setAddressLabel(""); setDetailsOpen(false); setPinFeedback(""); setSavingPin(false);
        setMessage("");
    }, [invalidateArea]);

    const observeCustomerPhone = useCallback((phone: string | undefined) => {
        const previous = observedPhone.current;
        if (phone === previous) return;
        observedPhone.current = phone;
        setCurrentAddressOwner(phone);
        const draft = getDeliveryLocationDraft();
        if (draft && draft.owner !== phone) setDeliveryLocationDraft(undefined);
        setAddressBook(null);
        setSavedAddressError("");
        // The first observation establishes a scope for an already-running anonymous area check.
        if (previous === null) return;
        if (previous || selectedSavedAddress.current) clearCustomerAddress();
        else forgetAreaRequest();
        setVerificationAttemptKey(null);
        setRecoveryMessage("");
        revision.current++;
        setLocationSaveFailure(null);
        setAccepted(null);
        setCheckoutMessage("");
        checkoutAttempt.current = null;
    }, [clearCustomerAddress, forgetAreaRequest]);

    useEffect(() => {
        let mounted = true;
        leftPage.current = false;
        queueMicrotask(() => {if (mounted) setRecovery(readDeliveryCheckoutAttempt());});
        return () => {
            mounted = false;
            leftPage.current = true;
            areaRequest.current?.abort();
            areaRequest.current = null;
            lastCapacityCheck.current = null;
        };
    }, []);

    useEffect(() => {
        if (!features?.deliveryCheckout) return;
        function invalidateAccount(reason: "identity" | "history" | "foreground") {
            lastAutoQuoteKey.current = "";
            setAddressBook(null);
            setSavedAddressError("");
            setIdentity(null);
            setIdentityChecked(false);
            setRecheckingAccount(reason !== "identity" || !!observedPhone.current || recheckOnForeground.current);
            identityGeneration.current++;
            setGuestAllowed(false);
            setCustomerName("");
            setCustomerPhone("");
            setAccepted(null);
            revision.current++;
            setLocationSaveFailure(null);
            checkoutAttempt.current = null;
            // Sign-in, logout, and profile edits share this event. Only the server can confirm
            // which account can reopen a previously submitted reservation.
            verifiedAccountScope.current = null;
            if (reason === "history" || (reason === "identity" && selectedSavedAddress.current)) clearCustomerAddress();
            else if (reason === "identity") forgetAreaRequest();
        }
        function recheckAccount(reason: "identity" | "history") {
            if (leftPage.current) return;
            verificationBusy.current = false;
            deferredVerificationRefresh.current = false;
            invalidateAccount(reason);
            setIdentityRevision(value => value + 1);
        }
        function onVisibilityChange() {
            if (leftPage.current) return;
            if (document.visibilityState === "hidden") {
                if (recheckOnForeground.current) return;
                recheckOnForeground.current = true;
                // A pending identity check can still become authenticated while hidden.
                if (observedPhone.current !== undefined) {
                    pageSuspensionCount.current++;
                    flushSync(() => invalidateAccount("foreground"));
                }
            } else if (recheckOnForeground.current) {
                recheckOnForeground.current = false;
                if (observedPhone.current === undefined && verificationBusy.current) {
                    deferredVerificationRefresh.current = true;
                    return;
                }
                setIdentityRevision(value => value + 1);
            }
        }
        function hidePage(event: PageTransitionEvent) {
            if (!event.persisted) return;
            leftPage.current = true;
            recheckOnForeground.current = false;
            pageSuspensionCount.current++;
            // Clear private inputs before the browser can save a snapshot for Back or Forward.
            flushSync(() => invalidateAccount("history"));
        }
        function restorePage(event: PageTransitionEvent) {
            if (!event.persisted) return;
            leftPage.current = false;
            recheckOnForeground.current = false;
            recheckAccount("history");
        }
        const unsubscribe = subscribeCustomerIdentityChanges(() => recheckAccount("identity"), {revalidateOnResume: false});
        document.addEventListener("visibilitychange", onVisibilityChange);
        window.addEventListener("pagehide", hidePage);
        window.addEventListener("pageshow", restorePage);
        return () => {
            unsubscribe();
            document.removeEventListener("visibilitychange", onVisibilityChange);
            window.removeEventListener("pagehide", hidePage);
            window.removeEventListener("pageshow", restorePage);
        };
    }, [features?.deliveryCheckout, clearCustomerAddress, forgetAreaRequest]);

    useEffect(() => {
        if (cartContext.current === activeCartKey) return;
        cartContext.current = activeCartKey;
        areaRequest.current?.abort();
        areaRequest.current = null;
        lastCapacityCheck.current = null;
        revision.current++;
        checkoutAttempt.current = null;
        queueMicrotask(() => {
            setLocationSaveFailure(null);
            setLocationAvailability(null);
            setPending(false);
            setQuote(null); setAsapBrowseOffered(false); setChecked(null); setSelectedWindowId(null); setAccepted(null);
            setMessage("Your branch or cart changed. Check delivery availability again.");
        });
    }, [activeCartKey]);

    const onIdentity = useCallback((session: CustomerSession) => {
        if (leftPage.current || recheckOnForeground.current || document.visibilityState === "hidden") return;
        const phone = session.authenticated ? session.phone : undefined;
        // The private address-book request owns initial identity, recovery and saved addresses.
        // A panel response may initiate a fresh check, but cannot authorize private operations.
        if (observedPhone.current === null) return;
        if (phone !== observedPhone.current) {
            verifiedAccountScope.current = null;
            observeCustomerPhone(phone);
            identityGeneration.current++;
            setIdentityChecked(false);
            setRecheckingAccount(true);
            setIdentity(null);
            setIdentityRevision(value => value + 1);
            return;
        }
        const contact = verifiedCheckoutContact(session);
        if (contact) {setCustomerName(contact.name); setCustomerPhone(contact.phone);}
    }, [observeCustomerPhone]);

    function completeDeliveryVerification(session: CustomerSession) {
        const promoted = session.authenticated && modernDeliveryEnabled(features) && !locationOnly && !scheduleOnly
            && locationConfirmed && !leftPage.current && !recheckOnForeground.current && document.visibilityState === "visible"
            ? verifiedGuestDeliveryDraft(getDeliveryLocationDraft(), observedPhone.current, session.phone)
            : undefined;
        if (!promoted) {
            void onIdentity(session);
            notifyCustomerIdentityChanged();
            return;
        }
        // Invalidate all old account state first. Restore only the explicitly verified guest's
        // anonymous destination, never a previous account's address, accepted price or hold.
        notifyCustomerIdentityChanged();
        void onIdentity(session);
        if (observedPhone.current !== promoted.owner || leftPage.current) return;
        setDeliveryLocationDraft(promoted);
        locationRestoreHandled.current = true;
        selectedSavedAddress.current = true;
        confirmedAddress.current = promoted;
        setLocality(promoted.locality); setPostalCode(promoted.postalCode); setAddressLine(promoted.addressLine);
        setDevicePoint(promoted.point); setPinNeedsConfirmation(false); setMapOpen(false);
        setLocationState("received"); setDetailsOpen(true); setLocationConfirmed(true);
        setServiceDate(promoted.arrivalPreference?.date ?? "");
        setArrivalTime(promoted.arrivalPreference?.time ?? suggestedDeliveryTime(businessDateOffset(0)));
        lastAutoQuoteKey.current = "";
        setQuoteRefresh(value => value + 1);
    }

    useEffect(() => {
        if (!features?.deliveryCheckout || leftPage.current) return;
        if (document.visibilityState === "hidden") {
            recheckOnForeground.current = true;
            return;
        }
        const controller = new AbortController();
        const generationAtStart = identityGeneration.current;
        const current = () => !controller.signal.aborted
            && generationAtStart === identityGeneration.current && !recheckOnForeground.current;
        const readSession = () => apiClient<DeliverySession>("/api/customer/identity/me?includeAddresses=true", {
            credentials: "include", signal: AbortSignal.any([controller.signal, AbortSignal.timeout(8000)])
        });
        // A slow address-book request must not permanently hide saved addresses after a
        // concurrent identity or quote check. Retry once under the same account generation.
        void readSession().catch(error => {
            const retryable = error instanceof ApiError ? error.status === 0 || error.status >= 500
                : error instanceof DOMException && ["AbortError", "TimeoutError"].includes(error.name);
            if (!current() || !retryable) throw error;
            return readSession();
        }).then(async session => {
            const phone = session.authenticated ? session.phone : undefined;
            const scope = await deliveryAccountScope(phone);
            if (!current()) return;
            if (session.authenticated && (!phone || !session.checkoutScope)) throw new Error("Incomplete customer session");
            const previousPhone = observedPhone.current;
            const quoteCheck = quoteIdentityCheck.current?.generation === generationAtStart ? quoteIdentityCheck.current : null;
            quoteIdentityCheck.current = null;
            const sameQuoteAccount = !!quoteCheck && previousPhone === phone
                && quoteCheck.scope === (phone ? session.checkoutScope : null);
            observeCustomerPhone(phone);
            // A quote refresh must not overwrite a recipient name for the same verified account.
            // A changed subject (even with the same phone) must not reuse its previous address.
            if (quoteCheck && !sameQuoteAccount && previousPhone === phone) {
                clearCustomerAddress();
                setDeliveryLocationDraft(undefined);
            }
            if (!sameQuoteAccount && (previousPhone !== phone || !verifiedAccountScope.current)) {
                const contact = verifiedCheckoutContact(session);
                setCustomerName(contact?.name ?? "");
                setCustomerPhone(contact?.phone ?? "");
                setContactEditing(false);
            }
            verifiedAccountScope.current = phone ? session.checkoutScope ?? null : null;
            setIdentity(session);
            {
                setRecovery(phone ? readDeliveryCheckoutAttempt(scope) : readDeliveryCheckoutAttempt());
                const draft = getDeliveryLocationDraft();
                if (!locationRestoreHandled.current && draft && draft.owner === phone) {
                    confirmedAddress.current = draft;
                    setLocality(draft.locality);
                    setPostalCode(draft.postalCode);
                    setAddressLine(draft.addressLine);
                    setDevicePoint(draft.point);
                    setPinNeedsConfirmation(locationOnly);
                    setLocationState("received");
                    setDetailsOpen(true);
                    setLocationConfirmed(!locationOnly);
                    if (locationOnly) setMapOpen(true);
                    setServiceDate(draft.arrivalPreference?.date ?? draft.schedule?.date ?? "");
                    setArrivalTime(draft.arrivalPreference?.time ?? suggestedDeliveryTime(draft.schedule?.date ?? businessDateOffset(0)));
                    // Clear this private draft from the screen if the account changes.
                    selectedSavedAddress.current = true;
                }
                if (!locationRestoreHandled.current && !draft) setArrivalTime(suggestedDeliveryTime(businessDateOffset(0)));
                locationRestoreHandled.current = true;
            }
            setAddressBook(phone ? {owner: phone, addresses: session.addresses ?? []} : null);
            setSavedAddressError("");
            setIdentityChecked(true);
            setRecheckingAccount(false);
        }).catch(() => {
            if (!current()) return;
            verifiedAccountScope.current = null;
            setAddressBook(null);
            setIdentity(null);
            setIdentityChecked(false);
            setRecheckingAccount(false);
            if (observedPhone.current || selectedSavedAddress.current) clearCustomerAddress();
            setSavedAddressError("We could not verify your account. Try again to use saved addresses or continue checkout.");
        });
        return () => controller.abort();
    }, [features?.deliveryCheckout, identityRevision, quoteIdentityRevision, addressRetry, observeCustomerPhone, clearCustomerAddress, locationOnly]);

    function invalidatePrice() {
        autoPriceKey.current = "";
        revision.current++;
        setLocationSaveFailure(null);
        setAccepted(null); setCheckoutMessage(""); checkoutAttempt.current = null;
    }

    function chooseSavedAddress(id: number) {
        if (addressBook?.owner !== observedPhone.current || recheckOnForeground.current) return;
        const address = savedAddresses.find(item => item.id === id);
        if (!address) return;
        locationRestoreHandled.current = true;
        gpsRequest.current++;
        invalidateArea();
        selectedSavedAddress.current = true;
        setLocality(address.locality);
        setPostalCode(address.postalCode);
        setAddressLine(address.addressLine);
        const point = savedDeliveryPoint(address);
        const reuse = !!point && modernDeliveryEnabled(features);
        confirmedAddress.current = point ? address : null;
        setSavedId(id);
        setAddressLabel("");
        setEditSavedDetails(false);
        setDetailsOpen(true);
        setMapOpen(!!features?.deliveryAddressBoundaries && ((locationOnly && !reuse) || !point));
        setDevicePoint(point);
        setGpsAccuracy(null);
        setPinNeedsConfirmation(!!point && locationOnly && !reuse && !!features?.deliveryAddressBoundaries);
        setLocationState(point ? "received" : "idle");
        setPinFeedback("");
        setMessage(point || !features?.deliveryAddressBoundaries ? ""
            : "Confirm the spot on the map for this saved address.");
    }

    function editDestination(field: "addressLine" | "locality" | "postalCode", value: string, checkoutAddress = false) {
        locationRestoreHandled.current = true;
        // Cancel a GPS fix that started before the customer began editing the destination.
        gpsRequest.current++;
        if (locationState === "locating") setLocationState(devicePoint ? "received" : "idle");
        const previous = confirmedAddress.current?.[field];
        if (features?.deliveryAddressBoundaries && devicePoint && previous !== undefined
            && previous.trim() !== value.trim()) {
            setPinNeedsConfirmation(true);
            setLocationConfirmed(false);
            setMessage("Address changed. Review the map pin before continuing.");
        } else if (!pinNeedsConfirmation) setMessage("");
        setSavedId(null);
        // Legacy street edits invalidate the price. Moving a point invalidates capacity too.
        if (checkoutAddress) invalidatePrice();
        else invalidateArea();
    }

    function addressSessionChanged(error: unknown) {
        if (!(error instanceof ApiError) || ![401, 403, 409].includes(error.status)) return false;
        verifiedAccountScope.current = null;
        identityGeneration.current++;
        setIdentityChecked(false);
        setIdentity(null);
        setAddressBook(null);
        setRecheckingAccount(true);
        setGuestAllowed(false);
        setCustomerName("");
        setCustomerPhone("");
        clearCustomerAddress();
        setDeliveryLocationDraft(undefined);
        setSavedAddressError("Your account changed. Checking your account again before continuing.");
        setIdentityRevision(value => value + 1);
        return true;
    }

    async function savePinForAddress() {
        const address = savedAddresses.find(item => item.id === savedId);
        if (!address || !devicePoint || !addressBook || savingAddress.current || savingPin || locationState === "locating" || pinNeedsConfirmation
            || address.addressLine !== addressLine || address.locality !== locality || address.postalCode !== postalCode) return;
        const owner = addressBook.owner;
        const expectedCheckoutScope = verifiedAccountScope.current;
        if (!identityChecked || recheckingAccount || !expectedCheckoutScope || owner !== observedPhone.current) return;
        const generation = identityGeneration.current;
        const atRevision = revision.current;
        const point = devicePoint;
        savingAddress.current = true;
        setSavingPin(true);
        setPinFeedback("");
        try {
            await writeAddressPin(address, point, expectedCheckoutScope);
            if (leftPage.current || generation !== identityGeneration.current || observedPhone.current !== owner) return;
            setAddressBook(current => current?.owner === owner ? {
                ...current, addresses: current.addresses.map(item => item.id === address.id ? {...item, ...point} : item),
            } : current);
            if (revision.current === atRevision) setPinFeedback("Location saved for next time.");
        } catch (error) {
            if (!leftPage.current && generation === identityGeneration.current) {
                if (addressSessionChanged(error)) return;
                if (revision.current === atRevision) setPinFeedback("The pin could not be saved. You can still check delivery with it.");
            }
        } finally {
            savingAddress.current = false;
            if (!leftPage.current) setSavingPin(false);
        }
    }

    function startAreaRequest() {
        areaRequest.current?.abort();
        const controller = new AbortController();
        areaRequest.current = controller;
        setPending(true);
        return controller;
    }

    function finishAreaRequest(controller: AbortController) {
        if (areaRequest.current !== controller) return;
        areaRequest.current = null;
        setPending(false);
    }

    function matchesCurrentCart(request: CapacityCheckRequest, fingerprint: string) {
        const currentCart = parseCart(getCartSnapshot());
        const currentBranch = parseStoredBranch(getStoredBranchSnapshot())?.id;
        return (!currentBranch || request.branchId === currentBranch) && request.branchId === currentCart.branchId &&
            !currentCart.meals?.length && fingerprint === createCartFingerprint(currentCart.items);
    }

    async function loadCapacityQuote(request: CapacityCheckRequest, fingerprint: string, failureMessage: string) {
        if (!matchesCurrentCart(request, fingerprint)) return;
        const controller = startAreaRequest();
        autoPriceKey.current = "";
        setAlternative(undefined);
        const cartSnapshot = getCartSnapshot(), location = getDeliveryLocationDraft();
        const branchSnapshot = getStoredBranchSnapshot();
        const check = {request, fingerprint};
        const identityAtStart = identityGeneration.current;
        // A foreground identity refresh suspends private checkout but preserves an unchanged public
        // quote. Actual account changes, history navigation and address edits forget the request.
        const current = () => !controller.signal.aborted && !leftPage.current
            && lastCapacityCheck.current === check && getCartSnapshot() === cartSnapshot
            && getStoredBranchSnapshot() === branchSnapshot && getDeliveryLocationDraft() === location
            && matchesCurrentCart(request, fingerprint);
        // Save the submitted request before awaiting it so a release can restart even an in-flight
        // check. Location stays in page memory and is discarded on checkout identity changes.
        lastCapacityCheck.current = check;
        try {
            const response = await readDeliveryAvailability(signal => apiClient<Quote>(modernDeliveryEnabled(features) && !scheduleOnly ? "/api/storefront/delivery/quote?includePrice=true" : "/api/storefront/delivery/quote", {
                method: "POST", credentials: "omit", body: JSON.stringify(request), signal
            }), AbortSignal.any([controller.signal, AbortSignal.timeout(20_000)]), current);
            if (!current()) return;
            const result = {...response, provisionalWindows: response.provisionalWindows.map(window => ({
                ...window, paymentDeadline: response.paymentDeadlines?.[String(window.id)]
            }))};
            setQuote(result);
            setArrivalClock(Date.now());
            if (result.coverageStatus) {
                void apiClient<DeliveryOption | undefined>("/api/storefront/delivery/alternatives", {
                    method: "POST", credentials: "omit", body: JSON.stringify(request),
                    signal: AbortSignal.any([controller.signal, AbortSignal.timeout(8000)]),
                }).then(option => {
                    if (option && option.branchId !== request.branchId && current())
                        setAlternative({option, request, fingerprint});
                }).catch(() => { /* The selected branch result and pickup remain available. */ });
            }
            const {latitude, longitude} = request;
            if (features?.deliveryCheckout && latitude != null && longitude != null && result.provisionalWindows.length > 0) {
                // Authoritative recheck on checkout entry replaces the panel's independent read.
                // Do not supersede a foreground or initial account check already in flight.
                if (!scheduleOnly && !locationOnly && identityChecked && identityAtStart === identityGeneration.current
                    && !recheckOnForeground.current && !checkoutBusy.current) {
                    quoteIdentityCheck.current = {generation: ++identityGeneration.current, scope: verifiedAccountScope.current};
                    verifiedAccountScope.current = null;
                    setIdentityChecked(false);
                    setIdentity(null);
                    setAddressBook(null);
                    setGuestAllowed(false);
                    setQuoteIdentityRevision(value => value + 1);
                }
                setChecked({request: {...request, latitude, longitude}, fingerprint});
                const location = getDeliveryLocationDraft();
                const schedule = location?.schedule;
                const selected = location?.owner === (observedPhone.current ?? undefined)
                    && location?.point.latitude === latitude && location.point.longitude === longitude
                    && location.locality === request.locality && location.postalCode === request.postalCode
                    && schedule?.branchId === request.branchId && schedule.fingerprint === fingerprint
                    && schedule.date === request.serviceDate && result.provisionalWindows.some(window => window.id === schedule.windowId);
                if (modernDeliveryEnabled(features) && !scheduleOnly) {
                    const preference = location?.arrivalPreference;
                    const window = preference && preference.branchId !== request.branchId ? undefined
                        : chooseDeliveryWindow(result.provisionalWindows.filter(window => deliveryWindowIsFuture(window)), preference);
                    setSelectedWindowId(window?.id ?? null);
                    setMessage(window ? deliveryPriceRejection(result.priceStatus, result.road?.minimum) || "Delivery estimate ready."
                        : preference ? "Your requested time is unavailable. Change your delivery time in the menu." : "No current delivery time is available. Check again or choose a later time.");
                } else {
                    if (selected && schedule) setSelectedWindowId(schedule.windowId);
                    setMessage(selected ? "Your selected delivery time is still available."
                        : "Delivery windows found. Choose an available time.");
                }
            } else {
                setMessage(result.notice);
            }
        } catch {
            if (current()) setMessage(failureMessage);
        } finally {
            finishAreaRequest(controller);
        }
    }

    async function confirmDeliveryBranch() {
        if (!alternative || switching || checkoutBusy.current || recovery || checkoutAttempt.current) return;
        const {option, request, fingerprint} = alternative;
        if (lastCapacityCheck.current?.request !== request || !matchesCurrentCart(request, fingerprint)) return;
        const version = revision.current;
        const cartSnapshot = getCartSnapshot();
        setSwitching(true);
        try {
            const destination = await getBranch(option.branchId, AbortSignal.timeout(8000));
            if (leftPage.current || version !== revision.current || cartSnapshot !== getCartSnapshot()
                || checkoutBusy.current || checkoutAttempt.current || !matchesCurrentCart(request, fingerprint)) return;
            if (destination.operational === false) {
                setMessage("The suggested branch is closed now. Your cart is ready to check again.");
                return;
            }
            const current = parseCart(cartSnapshot);
            // The customer confirmed this change. Keep every cart item and recalculate at checkout.
            const location = getDeliveryLocationDraft();
            if (location?.arrivalPreference && location.owner === (observedPhone.current ?? undefined)
                && location.point.latitude === request.latitude && location.point.longitude === request.longitude) {
                setDeliveryLocationDraft({...location, schedule: undefined,
                    arrivalPreference: {...location.arrivalPreference, branchId: destination.id}});
            }
            saveBranch(destination);
            saveCart({...current, branchId: destination.id});
            setAlternative(undefined);
        } catch {
            setMessage("The suggested branch could not be loaded. Try again or continue here.");
        } finally {
            setSwitching(false);
        }
    }

    async function refreshAfterClosedReservation(notice: string) {
        const previous = lastCapacityCheck.current;
        // A coverage-only request has no rider-capacity result to refresh after release.
        if (!previous && areaRequest.current) {
            invalidatePrice();
            setCheckoutMessage(`${notice} Checking your area.`);
            return;
        }
        invalidateArea();
        setMessage("");
        if (!previous || !features?.deliveryCapacity || !matchesCurrentCart(previous.request, previous.fingerprint)) {
            setCheckoutMessage(`${notice} Check your area to continue.`);
            return;
        }
        setCheckoutMessage(`${notice} ${modernDeliveryEnabled(features) ? "Checking the updated delivery total." : "Review the delivery price to continue."}`);
        await loadCapacityQuote(previous.request, previous.fingerprint,
            "Could not refresh delivery availability. Check your area again.");
    }

    async function submit(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();
        if (cartEditBusy.current) return;
        const action = (event.nativeEvent as SubmitEvent).submitter?.getAttribute("value");
        const checkoutAsap = !scheduleOnly && !locationOnly && modernDeliveryEnabled(features)
            && (action === "asap" || action === "browse-asap");
        if (checkoutAsap) {
            const saved = getDeliveryLocationDraft();
            if (!saved || saved.owner !== (observedPhone.current ?? undefined) || pending || cartEditPending
                || checkoutBusy.current || checkoutAttempt.current || recovery || checkoutPending) return;
        }
        if (locationState === "locating") return;
        if (features?.deliveryAddressBoundaries && pinNeedsConfirmation) {
            setMapOpen(true);
            setMessage("Confirm the delivery location on the map before continuing.");
            return;
        }
        if (locationOnly && features?.deliveryAddressBoundaries && features.deliveryCheckout) {
            if (!identityChecked || recheckingAccount || recheckOnForeground.current) {
                setMessage("Wait for your account check, then try again.");
                return;
            }
            if (savingAddress.current || savingPin || areaRequest.current) return;
            const continueWithoutSaving = (event.nativeEvent as SubmitEvent).submitter?.getAttribute("value") === "skip-location-save";
            const owner = observedPhone.current ?? undefined;
            const previousDraft = getDeliveryLocationDraft();
            const previousPreference = modernDeliveryEnabled(features) && previousDraft?.owner === owner
                ? previousDraft?.arrivalPreference : undefined;
            const label = addressLabel.trim();
            const point = devicePoint;
            const createAddress = !!(features.customerAccountHub && owner && label && savedId === null);
            if (!point && !createAddress) {
                setMessage("Choose a spot on the map or use your current location to continue with delivery.");
                return;
            }
            const location = {owner, locality: locality.trim(), postalCode, addressLine: addressLine.trim()};
            // Remember the destination even if saving or checking coverage fails.
            if (point) confirmedAddress.current = location;
            if (continueWithoutSaving && (!point || locationSaveFailure !== revision.current)) return;
            const missingPin = point && features.customerAccountHub && savedAddresses.find(address =>
                address.id === savedId && (address.latitude == null || address.longitude == null || locationSaveFailure === revision.current)
                && address.addressLine === location.addressLine && address.locality === location.locality
                && address.postalCode === location.postalCode);
            if (!continueWithoutSaving && owner && (createAddress || missingPin)) {
                const expectedCheckoutScope = verifiedAccountScope.current;
                if (!expectedCheckoutScope) {
                    setMessage("Verify your account again before saving this address.");
                    setAddressRetry(value => value + 1);
                    return;
                }
                const atRevision = revision.current;
                const generation = identityGeneration.current;
                const stillCurrent = () => !leftPage.current && revision.current === atRevision
                    && generation === identityGeneration.current && observedPhone.current === owner;
                savingAddress.current = true;
                setSavingPin(true);
                setLocationSaveFailure(null);
                setMessage("");
                try {
                    const address = missingPin || await apiClient<SavedAddress>("/api/customer/identity/account/addresses", {
                        method: "POST", credentials: "include", signal: AbortSignal.timeout(8000),
                        body: JSON.stringify({label, locality: location.locality, postalCode, addressLine: location.addressLine, expectedCheckoutScope}),
                    });
                    if (!stillCurrent()) return;
                    // The address POST can succeed even when the subsequent pin PUT fails.
                    // Retain its ID so retries update that address and the UI reflects the save.
                    setAddressBook(current => {
                        const addresses = current?.owner === owner ? current.addresses : [];
                        return {owner, addresses: addresses.some(item => item.id === address.id)
                            ? addresses.map(item => item.id === address.id ? address : item) : [...addresses, address]};
                    });
                    setSavedId(address.id);
                    setAddressLabel("");
                    if (point) await writeAddressPin(address, point, expectedCheckoutScope);
                    if (!stillCurrent()) return;
                    const saved = point ? {...address, ...point} : address;
                    setAddressBook(current => {
                        const addresses = current?.owner === owner ? current.addresses : [];
                        return {owner, addresses: addresses.some(item => item.id === saved.id)
                            ? addresses.map(item => item.id === saved.id ? saved : item) : [...addresses, saved]};
                    });
                    setSavedId(saved.id);
                    if (!point) {
                        setAddressLabel("");
                        setMapOpen(true);
                        setMessage("Address saved. Choose its spot on the map to use it for delivery.");
                        return;
                    }
                } catch (error) {
                    if (!leftPage.current && generation === identityGeneration.current && addressSessionChanged(error)) return;
                    if (stillCurrent()) {
                        if (point) setLocationSaveFailure(atRevision);
                        else setMessage("The address could not be saved. Try again or choose a spot on the map to continue.");
                    }
                    return;
                } finally {
                    savingAddress.current = false;
                    if (!leftPage.current) setSavingPin(false);
                }
            }
            if (point) {
                let destinationBranch = branch?.id;
                if (modernDeliveryEnabled(features) && features.deliveryCapacity) {
                    const version = revision.current, generation = identityGeneration.current;
                    const branchSnapshot = getStoredBranchSnapshot(), cartSnapshot = getCartSnapshot();
                    const controller = startAreaRequest();
                    const signal=AbortSignal.any([controller.signal,AbortSignal.timeout(20_000)]);
                    setLocationAvailability(null);
                    const current = () => !controller.signal.aborted && !leftPage.current && revision.current === version &&
                        identityGeneration.current === generation && observedPhone.current === owner &&
                        getStoredBranchSnapshot() === branchSnapshot && getCartSnapshot() === cartSnapshot
                        && getDeliveryLocationDraft() === previousDraft;
                    try {
                        // A first-time delivery customer should not have to choose a shop branch.
                        // Never silently move a cart that is already tied to a branch.
                        const hasCart = cart.items.length > 0 || !!cart.meals?.length;
                        const candidates = hasCart
                            ? cart.branchId ? [await getBranch(cart.branchId,signal)] : branch ? [branch] : []
                            : (await getActiveBranches(signal)).filter(candidate=>candidate.active)
                                .sort((a,b)=>Number(b.id===branch?.id)-Number(a.id===branch?.id)||a.id-b.id);
                        let result:LocationAvailability={covered:false,availableNow:false};
                        let failed=false;
                        // Keep at most two independent checks in flight. A slow branch cannot
                        // consume the entire shared deadline before its neighbour is queried.
                        const checkCandidate = async (candidate: Branch, wave: AbortSignal) => {
                            const branchSignal = AbortSignal.any([signal, wave, AbortSignal.timeout(candidates.length === 1 ? 20_000 : 10_000)]);
                            const checked = await readDeliveryAvailability(attemptSignal => apiClient<LocationAvailability>("/api/storefront/delivery/location-check", {
                                method:"POST", credentials:"omit", signal:attemptSignal,
                                body:JSON.stringify({branchId:candidate.id,postalCode:location.postalCode,...point,
                                    serviceDate:previousPreference?.date, preferredArrival:previousPreference?.time})
                            }), branchSignal, current);
                            return {...checked,branch:candidate};
                        };
                        let examined = 0;
                        for(let index=0; index<candidates.length && !signal.aborted; index+=2) {
                            if (!current()) return;
                            const wave = new AbortController();
                            const reads = candidates.slice(index,index+2).map(candidate => checkCandidate(candidate, wave.signal));
                            // Empty carts can use the first confirmed immediately available branch.
                            // A populated cart has exactly one candidate; never move it silently.
                            const firstEligible = new Promise<Awaited<ReturnType<typeof checkCandidate>>>(resolve => {
                                for (const read of reads) void read.then(checked => {
                                    if (checked.covered && checked.availableNow) resolve(checked);
                                }, () => {});
                            });
                            const outcome = await Promise.race([
                                firstEligible.then(winner => ({winner})),
                                Promise.allSettled(reads).then(outcomes => ({outcomes}))
                            ]);
                            wave.abort();
                            if (!current()) return;
                            if ("winner" in outcome) {result=outcome.winner; break;}
                            examined += outcome.outcomes.length;
                            for (const settled of outcome.outcomes) {
                                if (settled.status === "rejected") {failed=true; continue;}
                                const checked = settled.value;
                                if (!result.covered && (checked.reason === "TRANSIT_LIMIT" || (checked.reason === "PIN_UNREACHABLE" && result.reason !== "TRANSIT_LIMIT"))) result=checked;
                                if (checked.availableNow && checked.covered) {result=checked; break;}
                                if (checked.covered && (!result.covered || checked.menuCheckRequired && !result.menuCheckRequired
                                    || !result.menuCheckRequired && (result.reason === "PAUSED" || result.reason === "PRICING_UNAVAILABLE" || result.reason === "ZONE_SETUP_REQUIRED") && checked.reason !== "PAUSED" && checked.reason !== "PRICING_UNAVAILABLE" && checked.reason !== "ZONE_SETUP_REQUIRED")) result=checked;
                            }
                            if (result.availableNow) break;
                        }
                        if (!result.availableNow && examined < candidates.length) failed=true;
                        if (!current()) return;
                        if (failed && !result.covered) throw new Error("Incomplete coverage check");
                        setLocationAvailability(result);
                        if (!result.covered) {setMessage(result.reason === "PIN_UNREACHABLE"
                            ? "Move your map pin to an accessible entrance, or choose pickup."
                            : result.reason === "TRANSIT_LIMIT" ? "This address is outside our delivery time range. Choose another location or pickup."
                            : "Delivery is not available at this address. Choose another location or pickup."); return;}
                        if (!result.availableNow && !result.menuCheckRequired) {
                            setMessage(failed
                                ? "We couldn't confirm current delivery. You can check another date or choose pickup."
                                : (result.reason === "PRICING_UNAVAILABLE" || result.reason === "ZONE_SETUP_REQUIRED") ? "Delivery is temporarily unavailable at this address. Choose another location or pickup."
                                : result.reason === "PAUSED" ? "Delivery is temporarily paused. Please try again later or choose pickup."
                                : result.reason === "CLOSED" ? "Delivery is currently closed. Choose another time or pickup."
                                : previousPreference ? "Your requested delivery time is not available at this address. Choose another time or pickup."
                                : "Delivery is not available right now. You can schedule for later or choose pickup.");
                            return;
                        }
                        destinationBranch = result.branch?.id ?? destinationBranch;
                        if (result.branch && result.branch.id !== branch?.id) saveBranch(result.branch);
                    } catch {
                        if (current()) setMessage("Delivery is temporarily unavailable. Your location is still selected. Please try again shortly.");
                        return;
                    } finally {finishAreaRequest(controller);}
                }
                setDeliveryLocationDraft({...location, point,
                    arrivalPreference: modernDeliveryEnabled(features)
                        ? rebindDeliveryPreference(previousDraft,owner,destinationBranch) : undefined});
                router.push(browseHref);
            }
            return;
        }
        if (branch?.operational === false && !(scheduleOnly && modernDeliveryEnabled(features) && !cart.items.length && !cart.meals?.length)) {
            setMessage("This branch is closed. Choose an open branch before checking delivery.");
            return;
        }
        if ((cart.items.length || cart.meals?.length) && cart.branchId && branch?.id && cart.branchId !== branch.id) {
            setMessage("Your cart belongs to another branch. Review the cart before checking delivery.");
            return;
        }
        if(cart.meals?.length){setMessage("App-exclusive meals currently support pickup only. Keep your meal and choose pickup from the menu.");return;}
        if (!scheduleOnly && !checkoutAsap && modernDeliveryEnabled(features)) {
            const preference = getDeliveryLocationDraft()?.arrivalPreference;
            if (preference && !arrivalPreferenceIsFuture(preference)) {
                setMessage("Your scheduled time has passed. Choose another time from the menu.");
                return;
            }
        }
        const area = locality.trim();
        if (area.length < 2 || area.length > 120) {
            setMessage("Enter a locality between 2 and 120 characters.");
            return;
        }
        if (!features?.deliveryZones) {
            setMessage(`${area} is ready to check. Delivery availability is not confirmed yet.`);
            return;
        }
        const point = devicePoint;
        if (features.deliveryAddressBoundaries && !point) {
            setMessage("Use your location or choose the delivery spot on the map.");
            return;
        }
        if (point) confirmedAddress.current = {
            ...confirmedAddress.current, locality: area, postalCode,
            ...(addressLine.trim() ? {addressLine: addressLine.trim()} : {})
        };
        if ((scheduleOnly || checkoutAsap) && modernDeliveryEnabled(features)) {
            const branchId = branch?.id;
            const browseAsap = action === "browse-asap";
            const asap = action === "asap" || browseAsap;
            if (browseAsap && !asapBrowseOffered) return;
            const date = asap ? businessDateOffset(0) : serviceDate || features.today;
            const preference = {date, time: arrivalTime, branchId: branchId ?? 0};
            if (!branchId || !point || !identityChecked || recheckingAccount || recheckOnForeground.current
                || !/^\d{6}$/.test(postalCode) || addressLine.trim().length < 2 || addressLine.trim().length > 300
                || (!asap && (date < features.today || date > businessDateOffset(deliverySchedulingDays(features))
                || !arrivalPreferenceIsFuture(preference)))) {
                setMessage("Choose a future delivery time and confirm your address.");
                return;
            }
            // Check the whole existing cart before committing a new time. Keep every item even
            // when unavailable; an explicit browse action lets the customer review alternatives.
            const browseAnyway = action === "browse-anyway" || browseAsap;
            // Every valid selection supersedes any earlier asynchronous schedule request.
            forgetAreaRequest();
            const selectionRevision = ++revision.current;
            let scheduledBranch: Branch | undefined;
            {
                const controller=startAreaRequest();
                const version=revision.current, snapshot=getCartSnapshot();
                const generation=identityGeneration.current, selectedBranch=getStoredBranchSnapshot();
                const previousDraft=getDeliveryLocationDraft();
                if (scheduleOnly) setQuote(null);
                setMessage(checkoutAsap ? "Checking immediate delivery availability…" : "");
                if (!browseAsap) setAsapBrowseOffered(false);
                try {
                    const current = () => !controller.signal.aborted && !leftPage.current && revision.current === version
                        && identityGeneration.current === generation && getCartSnapshot() === snapshot
                        && getStoredBranchSnapshot() === selectedBranch && getDeliveryLocationDraft() === previousDraft;
                    const request = {branchId, locality:area, postalCode, serviceDate:date, preferredArrival:asap ? undefined : preference.time, ...point};
                    const signal = AbortSignal.any([controller.signal,AbortSignal.timeout(20_000)]);
                    if (cart.items.length && !browseAnyway) {
                        const result = await readDeliveryAvailability(attemptSignal => apiClient<Quote>("/api/storefront/delivery/quote", {
                            method:"POST", credentials:"omit", signal:attemptSignal,
                            body:JSON.stringify({...request,items:cart.items.map(item=>({productId:item.product.id,quantity:item.product.saleMode==="WEIGHT"?null:item.quantity,weightGrams:item.product.saleMode==="WEIGHT"?item.weightGrams:null}))})
                        }), signal, current);
                        if (!current()) return;
                        if (!chooseLiveDeliveryWindow(result,asap ? undefined : preference)) {
                            if (asap) setAsapBrowseOffered(true);
                            else setQuote(result);
                            const fallback = asap ? "Your cart cannot be delivered right now. Choose another time or review available items." : "Your cart cannot be delivered at this time.";
                            setMessage(result.provisionalWindows.length ? fallback : result.notice || fallback);
                            return;
                        }
                    } else {
                        // An empty cart (or explicit browse-alternatives action) still needs a
                        // valid delivery area, operational hours and rider capacity for that time.
                        const candidates = cart.items.length
                            ? [branch!]
                            : (await getActiveBranches(signal)).filter(candidate => candidate.active)
                                .sort((a,b)=>Number(b.id===branchId)-Number(a.id===branchId)||a.id-b.id);
                        if (!current()) return;
                        let failed = false;
                        let deferred: Branch | undefined;
                        let unavailableReason: LocationAvailability["reason"];
                        let openButUnavailable = false;
                        let pinUnreachable = false;
                        let transitLimited = false;
                        let coveredAddress = false;
                        for (let index=0; index<candidates.length && current() && !signal.aborted; index+=2) {
                            const wave = new AbortController();
                            const reads = candidates.slice(index,index+2).map(async candidate => {
                                const candidateSignal = AbortSignal.any([signal,wave.signal,AbortSignal.timeout(candidates.length === 1 ? 20_000 : 10_000)]);
                                const result = await readDeliveryAvailability(attemptSignal => apiClient<LocationAvailability>("/api/storefront/delivery/location-check", {
                                    method:"POST", credentials:"omit", signal:attemptSignal,
                                    body:JSON.stringify({...request,branchId:candidate.id})
                                }), candidateSignal, current);
                                return {candidate,result};
                            });
                            const firstAvailable = new Promise<Branch>(resolve => {
                                for (const read of reads) void read.then(({candidate,result}) => {
                                    if (result.covered && result.availableNow) resolve(candidate);
                                }, () => {});
                            });
                            const outcome = await Promise.race([firstAvailable.then(winner=>({winner})),
                                Promise.allSettled(reads).then(results=>({results}))]);
                            wave.abort();
                            if (!current()) return;
                            if ("winner" in outcome) {scheduledBranch=outcome.winner;break;}
                            for (const read of outcome.results) {
                                if (read.status==="rejected") {failed=true;continue;}
                                const {candidate,result}=read.value;
                                if (result.reason === "PIN_UNREACHABLE") pinUnreachable = true;
                                if (result.reason === "TRANSIT_LIMIT") transitLimited = true;
                                if (result.covered) coveredAddress = true;
                                if (result.covered && result.availableNow) {scheduledBranch=candidate;break;}
                                if (result.covered && result.menuCheckRequired && !deferred) deferred=candidate;
                                if (result.covered && !result.reason) openButUnavailable=true;
                                if (result.covered && result.reason && (!unavailableReason || result.reason === "CLOSED")) unavailableReason=result.reason;
                            }
                            if (scheduledBranch) break;
                        }
                        if (!current()) return;
                        scheduledBranch ??= deferred;
                        if (!scheduledBranch) {
                            if (failed || signal.aborted) throw new Error("Incomplete scheduled delivery check");
                            if (scheduleOnly) setQuote(null);
                            setMessage(transitLimited && !coveredAddress ? "This address is outside our delivery time range. Choose another location or pickup."
                                : pinUnreachable && !coveredAddress ? "Move your map pin to an accessible entrance, or choose pickup."
                                : !openButUnavailable && (unavailableReason === "PRICING_UNAVAILABLE" || unavailableReason === "ZONE_SETUP_REQUIRED") ? "Delivery is temporarily unavailable at this address. Choose another location or pickup."
                                : !openButUnavailable && unavailableReason === "PAUSED" ? "Delivery is temporarily paused. Please try again later or choose pickup."
                                : !openButUnavailable && unavailableReason === "CLOSED" ? "Delivery is currently closed. Choose another time or pickup."
                                : asap ? "Delivery is not available right now. Choose another time or pickup."
                                : "Delivery is not available at your selected time. Choose another time or pickup.");
                            return;
                        }
                    }
                } catch {
                    if(!controller.signal.aborted && !leftPage.current && revision.current === version && identityGeneration.current === generation
                        && getCartSnapshot() === snapshot && getStoredBranchSnapshot() === selectedBranch && getDeliveryLocationDraft() === previousDraft)
                        setMessage(asap ? "Could not check delivery right now. Please try again." : "Could not check delivery for that time. Please try again.");
                    return;
                } finally {finishAreaRequest(controller);}
            }
            if (revision.current !== selectionRevision || leftPage.current) return;
            if(!asap && !arrivalPreferenceIsFuture(preference)){setMessage("This time has passed. Choose another delivery time.");return;}
            if (scheduledBranch && scheduledBranch.id !== branchId) saveBranch(scheduledBranch);
            if (checkoutAsap && !browseAsap) {
                invalidateArea();
                lastAutoQuoteKey.current = "";
                setServiceDate(date);
                setQuoteRefresh(value => value + 1);
            }
            setDeliveryLocationDraft({owner: observedPhone.current ?? undefined, locality: area, postalCode,
                addressLine: addressLine.trim(), point, arrivalPreference: asap ? undefined : {...preference,branchId:scheduledBranch?.id ?? branchId}});
            if (!checkoutAsap || browseAsap) router.push("/menu");
            return;
        }
        invalidateArea();
        setMessage("");
        setMapOpen(false);
        const failure = "We could not check your area right now. Pickup is still available; try again later.";
        if (features.deliveryCapacity && cart.branchId && cart.items.length && (serviceDate || features.today)) {
            if (serviceDate && (serviceDate < features.today
                || serviceDate > businessDateOffset(deliverySchedulingDays(features)))) {
                setMessage("Your selected delivery date is no longer available. Choose a new date.");
                return;
            }
            const request = {branchId: cart.branchId, locality: area, postalCode, serviceDate: serviceDate || features.today,
                preferredArrival: modernDeliveryEnabled(features) ? getDeliveryLocationDraft()?.arrivalPreference?.time : undefined,
                latitude: features.deliveryAddressBoundaries ? point?.latitude ?? null : null,
                longitude: features.deliveryAddressBoundaries ? point?.longitude ?? null : null,
                items: cart.items.map(item => ({productId: item.product.id,
                    quantity: item.product.saleMode === "WEIGHT" ? null : item.quantity,
                    weightGrams: item.product.saleMode === "WEIGHT" ? item.weightGrams : null}))};
            await loadCapacityQuote(request, createCartFingerprint(cart.items), failure);
            return;
        }
        const controller = startAreaRequest();
        try {
            const result = await apiClient<Coverage>(`/api/storefront/delivery/coverage?locality=${encodeURIComponent(area)}&postalCode=${encodeURIComponent(postalCode)}`,
                {credentials: "omit", signal: AbortSignal.any([controller.signal, AbortSignal.timeout(8000)])});
            if (controller.signal.aborted) return;
            setMessage(result.configuredAreas.length
                ? "This area has a configured branch. Add items and choose an IST date to preview rider windows. Delivery is not confirmed."
                : result.notice);
        } catch {
            if (!controller.signal.aborted) setMessage(failure);
        } finally {
            finishAreaRequest(controller);
        }
    }

    function startCheckoutAction() {
        checkoutBusy.current = true;
        setCheckoutPending(true);
    }

    function finishCheckoutAction() {
        checkoutBusy.current = false;
        setCheckoutPending(false);
    }

    async function reviewPrice(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();
        if (!identityChecked || recheckingAccount || checkoutBusy.current || cartEditBusy.current || pinNeedsConfirmation || (modernDeliveryEnabled(features) && (pending || recovery || contactEditing || recheckingAccount || !identityChecked))) return;
        setCheckoutMessage(""); setAccepted(null);
        if (!features?.deliveryCheckout || !checked || !selectedWindowId ||
            (modernDeliveryEnabled(features) && (deliveryPriceRejection(quote?.priceStatus, quote?.road?.minimum) ||
                !quote?.provisionalWindows.some(window => window.id === selectedWindowId && deliveryWindowIsFuture(window)))) ||
            checked.request.branchId !== cart.branchId || (branch && checked.request.branchId !== branch.id) || checked.fingerprint !== createCartFingerprint(cart.items)
            || !matchesCurrentCart(checked.request, checked.fingerprint)) {
            setCheckoutMessage("Your cart or delivery check changed. Check your area again."); return;
        }
        if (!guestAllowed && !identity?.authenticated) {setCheckoutMessage("Verify your phone before continuing. Your cart is saved.");return;}
        const phone = customerPhone.replace(/\D/g, "");
        if (modernDeliveryEnabled(features) && identity?.authenticated && verifiedCheckoutContact(identity)?.phone !== phone) {
            setCheckoutMessage("Use your verified account phone number to continue."); return;
        }
        if (!/^[6-9][0-9]{9}$/.test(phone) || customerName.trim().length < 2 ||
            addressLine.trim().length < 2 || addressLine.trim().length > 300) {
            setCheckoutMessage("Enter your full address, name and a valid 10-digit Indian mobile number."); return;
        }
        if (devicePoint) confirmedAddress.current = {addressLine: addressLine.trim(), locality: locality.trim(), postalCode};
        const draft: DeliveryOrderDraft = {quote: checked.request, windowId: selectedWindowId,
            addressLine: addressLine.trim(), customerName: customerName.trim(), customerPhone: phone};
        const browserGeneration=checkoutIdentityGeneration();
        const requestRevision = revision.current;
        startCheckoutAction();
        try {
            const price = await previewDeliveryPrice(draft);
            if (leftPage.current || checkoutIdentityGeneration()!==browserGeneration || revision.current !== requestRevision ||
                checked.request.branchId !== parseCart(getCartSnapshot()).branchId ||
                checked.fingerprint !== createCartFingerprint(parseCart(getCartSnapshot()).items)) return;
            const window = quote?.provisionalWindows.find(candidate=>candidate.id===draft.windowId);
            const promised = displayedDeliveryArrival(window,price,true);
            if (parseBusinessTimestamp(price.expiresAt).getTime() <= Date.now()
                || modernDeliveryEnabled(features) && (!promised || !deliveryWindowIsFuture(promised))) {
                setCheckoutMessage("Delivery estimate changed. Checking the next available arrival.");
                setArrivalClock(Date.now()); lastAutoQuoteKey.current = ""; setQuoteRefresh(value => value+1);
                return;
            }
            if (price.windowId !== draft.windowId || price.serviceDate !== draft.quote.serviceDate) {
                setCheckoutMessage("Delivery timing changed. Check your estimate again.");
                return;
            }
            setAccepted({quote: price, draft, fingerprint: checked.fingerprint});
            checkoutAttempt.current = null;
        } catch (error) {
            if (checkoutIdentityGeneration()===browserGeneration && revision.current === requestRevision)
                setCheckoutMessage(error instanceof Error ? error.message : "Could not prepare a delivery price. Try again.");
        } finally {finishCheckoutAction();}
    }

    function openReservation(order: CreatedDeliveryOrder, attempt: DeliveryCheckoutAttempt, generation:string) {
        if(!isPendingOrderCurrent(generation,order.orderNumber))return;
        const pending = order.orderStatus === "PENDING_PAYMENT";
        const expired = order.reservationExpired ?? (parseBusinessTimestamp(order.reservationExpiresAt).getTime() <= Date.now());
        const paymentNeedsFollowUp = order.paymentStatus != null && order.paymentStatus !== "FAILED" && order.paymentStatus !== "EXPIRED";
        const closed = order.orderStatus === "CANCELLED" || order.orderStatus === "PAYMENT_FAILED" || (pending && expired);
        if (closed && !paymentNeedsFollowUp) {
            clearDeliveryCheckoutAttempt(attempt.idempotencyKey);checkoutAttempt.current=null;setRecovery(null);
            void releaseCheckout(attempt.idempotencyKey);
            void refreshAfterClosedReservation("That delivery reservation is closed.");
            return;
        }
        addOrderToHistory({orderNumber: order.orderNumber, createdAt: order.createdAt});
        if (!pending) {
            clearDeliveryCheckoutAttempt(attempt.idempotencyKey);checkoutAttempt.current=null;setRecovery(null);
            void releaseCheckout(attempt.idempotencyKey);
            router.push(`/orders/${encodeURIComponent(order.orderNumber)}`);
            return;
        }
        savePendingOrder({orderId: order.id, orderNumber: order.orderNumber, orderStatus: order.orderStatus,
            branchId: order.branchId, pickupSlotId: null, fulfillmentType: "DELIVERY",
            totalAmount: order.totalAmount, reservationExpiresAt: order.reservationExpiresAt,
            createdAt: order.createdAt, cartFingerprint: attempt.cartFingerprint,cartRevision:attempt.cartRevision,reviewedRevision:order.updatedAt},generation);
        if(!isPendingOrderCurrent(generation,order.orderNumber,true))return;
        clearDeliveryCheckoutAttempt(attempt.idempotencyKey);checkoutAttempt.current=null;setRecovery(null);
        void releaseCheckout(attempt.idempotencyKey);
        router.push(`/checkout/payment/${encodeURIComponent(order.orderNumber)}`);
    }

    async function resolvePreviousReservation(action: "recover" | "retire") {
        if (!recovery || checkoutBusy.current || !identityChecked) return;
        const attempt = recovery;
        const browserGeneration=checkoutIdentityGeneration();
        const accountGeneration = identityGeneration.current;
        const identityAtStart = observedPhone.current;
        startCheckoutAction();
        setRecoveryMessage("");
        function current() {
            return checkoutIdentityGeneration()===browserGeneration && !leftPage.current && accountGeneration === identityGeneration.current && observedPhone.current === identityAtStart;
        }
        try {
            if (action === "retire") {
                await retireDeliveryOrder(attempt.idempotencyKey, attempt.releaseKey, attempt.proof);
                if (!current()) return;
                clearDeliveryCheckoutAttempt(attempt.idempotencyKey);
                void releaseCheckout(attempt.idempotencyKey);
                if (checkoutAttempt.current?.idempotencyKey === attempt.idempotencyKey) checkoutAttempt.current = null;
                setRecovery(saved => saved?.idempotencyKey === attempt.idempotencyKey ? null : saved);
                if (!current()) return;
                setVerificationAttemptKey(null);
                await refreshAfterClosedReservation("Previous delivery attempt released.");
                return;
            }
            const order = await recoverDeliveryOrder(attempt.idempotencyKey, attempt.releaseKey);
            if (!current()) return;
            setVerificationAttemptKey(null);
            if (order && isPendingOrderCurrent(browserGeneration,order.orderNumber)) openReservation(order, attempt,browserGeneration);
            else setRecoveryMessage("We could not find the reservation yet. Check again, or review the same delivery details to retry.");
        } catch (error) {
            if (!current()) return;
            if (error instanceof ApiError && error.status === 410) {
                clearDeliveryCheckoutAttempt(attempt.idempotencyKey);
                void releaseCheckout(attempt.idempotencyKey);
                checkoutAttempt.current = null;
                setRecovery(null);
                setVerificationAttemptKey(null);
                await refreshAfterClosedReservation("That delivery reservation is closed.");
            } else if (error instanceof ApiError && [401, 403].includes(error.status)) {
                setVerificationAttemptKey(attempt.idempotencyKey);
                setRecoveryMessage("Verify the original phone number to recover your delivery reservation.");
            } else {
                setRecoveryMessage(action === "retire" && error instanceof ApiError && error.status === 409
                    ? "The previous reservation could not be released. Check its order and payment before starting another."
                    : "Could not check the previous delivery reservation. Please try again.");
            }
        } finally {finishCheckoutAction();}
    }

    async function placeOrder() {
        if (!features?.deliveryCheckout || !accepted || !identityChecked || recheckingAccount || recheckOnForeground.current || checkoutBusy.current || cartEditBusy.current || pinNeedsConfirmation) return;
        if (!guestAllowed && !identity?.authenticated) {setCheckoutMessage("Verify your phone before placing the order.");return;}
        if (modernDeliveryEnabled(features) && !checkoutAttempt.current &&
            !quote?.provisionalWindows.some(window => { const promised = displayedDeliveryArrival(window, accepted.quote, window.id === selectedWindowId); return !!promised && deliveryWindowIsFuture(promised); })) {
            setCheckoutMessage("Your delivery estimate expired. Check the updated arrival before paying.");
            setArrivalClock(Date.now()); return;
        }
        const submitted = accepted;
        const branchAtSubmission = parseStoredBranch(getStoredBranchSnapshot())?.id;
        const cartSnapshot=ensureCartRevision();
        const cartAtSubmission = parseCart(cartSnapshot);
        if (submitted.draft.quote.branchId !== cartAtSubmission.branchId ||
            (branchAtSubmission && submitted.draft.quote.branchId !== branchAtSubmission) ||
            submitted.fingerprint !== createCartFingerprint(cartAtSubmission.items) ||
            (parseBusinessTimestamp(accepted.quote.expiresAt).getTime() <= Date.now() && !checkoutAttempt.current)) {
            setAccepted(null); setCheckoutMessage("Your cart or price quote changed. Review the delivery price again."); return;
        }
        const browserGeneration=checkoutIdentityGeneration();
        const requestRevision = revision.current;
        const pageSuspensionCountAtSubmission = pageSuspensionCount.current;
        function stillCurrent() {
            const liveCart = parseCart(getCartSnapshot());
            return checkoutIdentityGeneration()===browserGeneration && !leftPage.current && revision.current === requestRevision
                && parseStoredBranch(getStoredBranchSnapshot())?.id === branchAtSubmission
                && liveCart.branchId === submitted.draft.quote.branchId
                && getCartSnapshot()===cartSnapshot
                && createCartFingerprint(liveCart.items) === submitted.fingerprint;
        }
        startCheckoutAction(); setCheckoutMessage("");
        try {
            const [draftDigest, accountScope] = await Promise.all([
                deliveryDraftDigest(submitted.draft), deliveryAccountScope(identity?.authenticated ? identity.phone : undefined)
            ]);
            if (!stillCurrent()) return;
            const saved = readDeliveryCheckoutAttempt(accountScope)
                ?? (checkoutAttempt.current?.accountScope === accountScope ? checkoutAttempt.current : null)
                ?? (recovery?.accountScope === accountScope ? recovery : null);
            if (saved && (saved.draftDigest !== draftDigest || (saved.cartRevision && saved.cartRevision!==getCartRevision(cartSnapshot)))) {
                setRecovery(saved);
                setCheckoutMessage("Check or release the previous delivery reservation before changing these details.");
                return;
            }
            const issued = submitted.quote.attempt;
            if (!saved && !issued) {
                setAccepted(null);
                setCheckoutMessage("Review the delivery price again to start a new reservation.");
                return;
            }
            const conflict = checkoutConflict("delivery");
            if (conflict) {setCheckoutMessage(conflict); return;}
            const attempt = saved ?? {...issued!, accountScope,
                cartFingerprint: submitted.fingerprint,cartRevision:getCartRevision(cartSnapshot), draftDigest};
            await claimCheckout("delivery",attempt.idempotencyKey,{releaseKey:attempt.releaseKey,proof:attempt.proof,recoverable:true,scope:identity?verifiedCheckoutScope(identity):undefined},stillCurrent);
            if(!stillCurrent())return;
            setRecovery(attempt);
            checkoutAttempt.current = attempt;
            saveDeliveryCheckoutAttempt(attempt);
            const order = await createDeliveryOrder({...submitted.draft,
                acceptedQuoteToken: submitted.quote.token, reservationReleaseKey: attempt.releaseKey, attemptProof: attempt.proof},
                attempt.idempotencyKey);
            if (checkoutIdentityGeneration()!==browserGeneration || !isPendingOrderCurrent(browserGeneration,order.orderNumber))return;
            if (!stillCurrent()) {
                if ((leftPage.current || pageSuspensionCount.current !== pageSuspensionCountAtSubmission) &&
                    readDeliveryCheckoutAttempt(attempt.accountScope)?.idempotencyKey === attempt.idempotencyKey) return;
                await abandonDeliveryOrder(order.orderNumber, attempt.releaseKey).catch(() => undefined);
                return;
            }
            openReservation(order, attempt,browserGeneration);
        } catch (error) {
            if (stillCurrent()) {
                setRecovery(checkoutAttempt.current);
                setCheckoutMessage(error instanceof Error ? error.message : "Could not reserve delivery. Please try again.");
            }
        } finally {finishCheckoutAction();}
    }

    function useLocation() {
        if (checkoutBusy.current || switching || savingAddress.current) return;
        locationRestoreHandled.current = true;
        // GPS belongs to the location selection, not the cart/quote revision. Selecting another
        // address, choosing a map point or clearing private address data explicitly supersedes it.
        const request = ++gpsRequest.current;
        const isCurrent = () => !leftPage.current && gpsRequest.current === request;
        invalidateArea();
        setMessage("");
        setPinFeedback("");
        setGpsAccuracy(null);
        if (features?.deliveryAddressBoundaries && devicePoint) {
            // A failed refresh must not silently use the previous point.
            setPinNeedsConfirmation(true);
            setMapOpen(true);
        }
        if (!window.isSecureContext || !navigator.geolocation) {
            setLocationState("unavailable");
            return;
        }
        setLocationState("locating");
        navigator.geolocation.getCurrentPosition(
            position => {
                if (!isCurrent()) return;
                // Always show a fresh GPS pin for explicit verification, including direct checkout.
                if (features?.deliveryAddressBoundaries) {
                    const {latitude, longitude, accuracy} = position.coords;
                    if (!Number.isFinite(latitude) || !Number.isFinite(longitude)
                        || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) {
                        setLocationState("unavailable");
                        return;
                    }
                    setGpsAccuracy(Number.isFinite(accuracy) && accuracy >= 0 ? Math.ceil(accuracy) : null);
                    setDevicePoint({latitude, longitude});
                    setPinNeedsConfirmation(true);
                    setDetailsOpen(true);
                    setMapOpen(true);
                    setPinFeedback("");
                    setMessage("");
                }
                invalidateArea();
                setLocationState("received");
            },
            () => {
                if (!isCurrent()) return;
                setLocationState("unavailable");
            },
            {enableHighAccuracy: true, timeout: 12000, maximumAge: 0}
        );
    }

    const modernDelivery = modernDeliveryEnabled(features);
    const chooseLocationFirst = locationOnly && features?.deliveryAddressBoundaries === true && features.deliveryCheckout;
    const hideSavedFields = (chooseLocationFirst || modernDelivery) && savedId !== null && !!devicePoint && !mapOpen
        && !!addressLine && !!locality && (!features?.deliveryZones || /^\d{6}$/.test(postalCode)) && !editSavedDetails;
    const hasWindows = !!(!pinNeedsConfirmation && !chooseLocationFirst && !recheckingAccount && features?.deliveryCheckout && checked && quote && quote.provisionalWindows.length > 0);
    const preference = getDeliveryLocationDraft()?.arrivalPreference;
    const selectedArrival = quote?.provisionalWindows.find(window => window.id === selectedWindowId);
    const authoritativeArrival = displayedDeliveryArrival(selectedArrival, accepted?.quote, true);
    // Keep the capacity cutoff even after pricing; token expiry alone cannot
    // extend the time available to initiate payment.
    const arrivalDeadline = selectedArrival ? Math.min(
        deliveryWindowDeadline(selectedArrival),
        authoritativeArrival ? deliveryWindowDeadline({...authoritativeArrival, paymentDeadline: undefined}) : Infinity) : Infinity;
    const scheduledDeadline = preference ? Date.parse(preference.date + "T" + preference.time + ":00+05:30") : Infinity;
    const acceptedDeadline = accepted ? parseBusinessTimestamp(accepted.quote.expiresAt).getTime() : Infinity;
    const windowExpired = !!selectedArrival && arrivalDeadline <= arrivalClock;
    const priceExpired = !!accepted && acceptedDeadline <= arrivalClock;
    const pricingRejection = deliveryPriceRejection(quote?.priceStatus, quote?.road?.minimum);
    const confirmedLines = accepted && !priceExpired ? accepted.quote.items : undefined;
    const confirmedByProduct = new Map(confirmedLines?.filter(line => line.productId != null)
        .map(line => [line.productId, line]));
    const cartLineEstimate = (item: typeof cart.items[number]) => Math.round(item.product.price *
        (item.product.saleMode === "WEIGHT" ? (item.weightGrams ?? 0) / 1000 : item.quantity) * 100) / 100;
    const needsLegacyPriceBreakdown = !!confirmedLines && cart.items.some(item =>
        confirmedByProduct.get(item.product.id)?.subtotal == null);
    useEffect(() => {
        if (scheduleOnly || locationOnly) return;
        const refreshClock = () => setArrivalClock(Date.now());
        const deadline = Math.min(
            arrivalDeadline > arrivalClock ? arrivalDeadline : Infinity,
            scheduledDeadline > arrivalClock ? scheduledDeadline : Infinity,
            acceptedDeadline > arrivalClock ? acceptedDeadline : Infinity);
        const timer = Number.isFinite(deadline)
            ? window.setTimeout(refreshClock, Math.max(0, Math.min(deadline - Date.now() + 1, 2_147_483_647)))
            : undefined;
        window.addEventListener("focus", refreshClock);
        document.addEventListener("visibilitychange", refreshClock);
        return () => {
            if (timer !== undefined) window.clearTimeout(timer);
            window.removeEventListener("focus", refreshClock);
            document.removeEventListener("visibilitychange", refreshClock);
        };
    }, [scheduleOnly, locationOnly, arrivalDeadline, scheduledDeadline, acceptedDeadline, arrivalClock]);
    useEffect(() => {
        if (!modernDelivery || scheduleOnly || locationOnly || checkoutPending || recovery
            || checkoutBusy.current || checkoutAttempt.current || recheckingAccount || !identityChecked) return;
        if (!windowExpired && !priceExpired) return;
        // Defer mutations until after paint; never invalidate an in-flight payment or recovery.
        const timer = window.setTimeout(() => {
            if (checkoutBusy.current || checkoutAttempt.current || recheckOnForeground.current) return;
            if (windowExpired) {
                invalidateArea();
                if (!preference) setServiceDate(businessDateOffset(0));
                setMessage("Your delivery estimate expired. Checking the next available arrival…");
                lastAutoQuoteKey.current = "";
                setQuoteRefresh(value => value + 1);
            } else {
                setAccepted(null);
                autoPriceKey.current = "";
                setCheckoutMessage("Updating your delivery total…");
                setPriceRetry(value => value + 1);
            }
        }, 0);
        return () => window.clearTimeout(timer);
    }, [modernDelivery, scheduleOnly, locationOnly, checkoutPending, recovery, recheckingAccount, identityChecked,
        windowExpired, priceExpired, preference, invalidateArea]);
    const dateOutOfRange = !!(features && ((serviceDate && (serviceDate < features.today
        || serviceDate > businessDateOffset(deliverySchedulingDays(features))))
        || (preference && !scheduleOnly && (!arrivalPreferenceIsFuture(preference) || preference.branchId !== branch?.id))));
    // Preserve legacy text fields while editing; do not permit payment with an unconfirmed pin.
    const showCheckout = !scheduleOnly && (modernDelivery
        ? hasWindows && selectedWindowId !== null && !dateOutOfRange && !windowExpired && !pricingRejection
        : !chooseLocationFirst && !recheckingAccount && !!features?.deliveryCheckout && !!checked && !!quote?.provisionalWindows.length);
    const priceForm = useRef<HTMLFormElement>(null);
    const priceKey = JSON.stringify([activeCartKey, selectedWindowId, arrivalDeadline, identityRevision, quoteIdentityRevision, customerName,customerPhone,addressLine,priceRetry,quoteRefresh]);
    const contactComplete = /^[6-9][0-9]{9}$/.test(customerPhone.replace(/\D/g,"")) && customerName.trim().length >= 2
        && customerName.trim().length <= 150 && addressLine.trim().length >= 2 && addressLine.trim().length <= 300;
    useEffect(() => {
        if (!modernDelivery || locationOnly || scheduleOnly || !showCheckout || !identityChecked || recheckingAccount
            || !contactComplete || contactEditing || (!identity?.authenticated && !guestAllowed) || checkoutPending
            || pending || cartEditPending || recovery || checkoutBusy.current || checkoutAttempt.current || accepted || autoPriceKey.current === priceKey) return;
        const timer=window.setTimeout(() => {
            if (checkoutBusy.current || cartEditBusy.current || checkoutAttempt.current || recheckOnForeground.current || leftPage.current) return;
            autoPriceKey.current=priceKey;
            priceForm.current?.requestSubmit();
        },250);
        return () => window.clearTimeout(timer);
    }, [modernDelivery,locationOnly,scheduleOnly,showCheckout,identityChecked,recheckingAccount,contactComplete,contactEditing,
        identity?.authenticated,guestAllowed,checkoutPending,pending,cartEditPending,recovery,accepted,priceKey]);
    const autoQuoteKey = JSON.stringify([activeCartKey,serviceDate,devicePoint?.latitude,devicePoint?.longitude,
        locality,postalCode,pinRevision,identityRevision,preference?.time,quoteRefresh]);
    const legacyAutoQuote = useRef(false);
    const displayedArrival = displayedDeliveryArrival(selectedArrival, accepted?.quote,
        hasWindows && !scheduleOnly && !dateOutOfRange && !windowExpired && !priceExpired);
    const deliveryRecovery = modernDelivery && !locationOnly && !scheduleOnly && locationConfirmed && !recovery
        && deliveryRecoveryRequired(dateOutOfRange, !!quote, !!selectedArrival);
    const [failedCartPhotos,setFailedCartPhotos]=useState<string[]>([]);
    async function increaseDeliveryItem(productId:number) {
        if(cartEditBusy.current||checkoutBusy.current||checkoutAttempt.current||recovery||!checked||!cart.branchId||!matchesCurrentCart(checked.request,checked.fingerprint))return;
        const product=cart.items.find(item=>item.product.id===productId)?.product;
        if(!product)return;
        const snapshot=getCartSnapshot(), location=getDeliveryLocationDraft(), version=revision.current;
        const generation=identityGeneration.current, branchSnapshot=getStoredBranchSnapshot();
        const current = () => !leftPage.current && revision.current===version && identityGeneration.current===generation
            && getCartSnapshot()===snapshot && getDeliveryLocationDraft()===location && getStoredBranchSnapshot()===branchSnapshot
            && matchesCurrentCart(checked.request,checked.fingerprint) && !checkoutBusy.current && !checkoutAttempt.current;
        const next=prospectiveDeliveryCart(parseCart(snapshot),cart.branchId,product,undefined,true);
        if(!next)return;
        cartEditBusy.current = true;
        setCartEditPending(true);
        try {
            const result=await readDeliveryAvailability(signal=>apiClient<Quote>("/api/storefront/delivery/quote",{method:"POST",credentials:"omit",signal,
                body:JSON.stringify({...checked.request,items:next.items.map(item=>({productId:item.product.id,quantity:item.product.saleMode==="WEIGHT"?null:item.quantity,weightGrams:item.product.saleMode==="WEIGHT"?item.weightGrams:null}))})}),AbortSignal.timeout(20_000),current);
            if(!current())return;
            if(!chooseLiveDeliveryWindow(result,location?.arrivalPreference)){setMessage(result.notice||"This quantity cannot be delivered together.");return;}
            saveCart(next);
        } catch {if(current())setMessage("Could not update your cart. Try again.");}
        finally {cartEditBusy.current = false; setCartEditPending(false);}
    }

    useEffect(() => {
        if (locationOnly || scheduleOnly || !locationConfirmed || !identityChecked || recheckingAccount
            || recovery || checkoutPending || cartEditPending || checkoutBusy.current || checkoutAttempt.current || dateOutOfRange || !cart.items.length || !dateForm.current) return;
        if (!modernDelivery) {
            if (legacyAutoQuote.current || !getDeliveryLocationDraft()?.schedule) return;
            legacyAutoQuote.current = true;
            dateForm.current.requestSubmit();
            return;
        }
        if (pinNeedsConfirmation || locationState === "locating" || mapOpen || lastAutoQuoteKey.current === autoQuoteKey) return;
        const timer = setTimeout(() => {
            if (cartEditBusy.current) return;
            lastAutoQuoteKey.current = autoQuoteKey;
            dateForm.current?.requestSubmit();
        }, 0);
        return () => clearTimeout(timer);
    }, [locationOnly, scheduleOnly, locationConfirmed, identityChecked, recheckingAccount, recovery, checkoutPending, dateOutOfRange,
        cart.items.length, modernDelivery, autoQuoteKey, pinNeedsConfirmation, locationState, mapOpen, cartEditPending]);

    function keepSchedule(window: Quote["provisionalWindows"][number]) {
        if (!identityChecked || recheckingAccount || recheckOnForeground.current || locationState === "locating" || pinNeedsConfirmation) return;
        if (!checked || !matchesCurrentCart(checked.request, checked.fingerprint)) {
            setMessage("Your cart changed. Check delivery times again.");
            return;
        }
        const {branchId, locality, postalCode, latitude, longitude} = checked.request;
        setDeliveryLocationDraft({
            owner: observedPhone.current ?? undefined,
            addressLine: addressLine.trim(),
            locality,
            postalCode,
            point: {latitude, longitude},
            schedule: {date: window.serviceDate, startsAt: window.startsAt, windowId: window.id, branchId, fingerprint: checked.fingerprint,
                label: `${window.startsAt.slice(0, 5)}–${window.endsAt.slice(0, 5)} IST`},
        });
        router.push("/menu");
    }

    const locationMap = <DeliveryMap center={devicePoint ?? (branch?.latitude != null && branch.longitude != null
        ? {latitude: branch.latitude, longitude: branch.longitude} : undefined)}
        points={devicePoint ? [devicePoint] : []}
        onVerificationChange={reportVisiblePin}
        onPick={point => {
            if (savingAddress.current || checkoutBusy.current || switching) return;
            locationRestoreHandled.current = true;
            gpsRequest.current++;
            invalidateArea(); setMessage(""); setPinFeedback(""); setDevicePoint(point); setGpsAccuracy(null);
            setPinNeedsConfirmation(true);
            setLocationState("received"); setDetailsOpen(true);
        }} />;

    // Presentation only: a manually selected address with an accepted quote deserves
    // the same compact review as a destination carried from the menu. Never use this
    // display predicate as proof of GPS, coverage, capacity or checkout authorization.
    const reviewedDestination = modernDelivery && !locationOnly && !scheduleOnly && showCheckout
        && !!accepted && !priceExpired && !!selectedArrival && !pinNeedsConfirmation
        && !alternative && message === "Delivery estimate ready.";
    const flow = <div className={`${styles.page} ${locationOnly ? styles.picker : ""} ${modernDelivery ? styles.modern : ""} ${modernDelivery && !locationOnly && !scheduleOnly ? styles.simpleCheckout : ""}`}>

            <div className={styles.frame}>
                <header className={chooseLocationFirst ? styles.pickerHeader : undefined}>
                    <Link className={styles.back} href={chooseLocationFirst ? browseHref : "/menu"}>&larr; {chooseLocationFirst ? "Back" : "Back to menu"}</Link>
                    <h1>{chooseLocationFirst ? "Delivery address" : scheduleOnly ? "Schedule delivery" : modernDelivery ? "Your cart" : "Book a delivery"}</h1>
                </header>

                {savedAddressError && <p role="status" className={styles.notice}>{savedAddressError} <button type="button" className={styles.outline} onClick={() => {
                    setSavedAddressError(""); setAddressRetry(value => value + 1);
                }}>Retry account check</button></p>}
                {!chooseLocationFirst && !scheduleOnly && features?.deliveryCheckout && recovery && (
                    <section className={styles.card} aria-label="Previous delivery reservation">
                        <div className={styles.actions}>
                            <button type="button" className={styles.action} disabled={checkoutPending || !identityChecked}
                                onClick={() => void resolvePreviousReservation("recover")}>
                                <T text="Check previous delivery reservation" />
                            </button>
                            <button type="button" className={styles.outline} disabled={checkoutPending || !identityChecked}
                                onClick={() => void resolvePreviousReservation("retire")}>
                                <T text="Release previous delivery reservation" />
                            </button>
                        </div>
                        {recoveryMessage && <p role="alert" className={styles.result}>{recoveryMessage}</p>}
                        {recoveryNeedsIdentity && <CustomerIdentityPanel authoritativeSession={identity} key={`${identityRevision}:${quoteIdentityRevision}`}
                            mode="checkout" onSessionChange={onIdentity} onVerificationBusyChange={reportVerificationBusy} />}
                    </section>
                )}
                {!showCheckout && checkoutMessage && <p role="alert" className={styles.result}>{checkoutMessage}</p>}
                <CheckoutRecoveryAction message={checkoutMessage} onRecovered={()=>setCheckoutMessage("")}/>

                {!chooseLocationFirst && (!modernDelivery || scheduleOnly || (!locationConfirmed && !reviewedDestination)) && <p className={styles.intro}>{scheduleOnly
                    ? "Choose when you’d like your order to arrive. The menu will show eligible items." : locationConfirmed
                    ? "We’ll check delivery times for your selected address." : "Choose where to deliver to see available times."}</p>}
                {!features ? <div role={error ? "alert" : "status"} className={styles.card}>
                    <p>{error ?? "Checking storefront settings..."}</p>
                    {error && <button type="button" onClick={retry}><T text="Try again" /></button>}
                </div> : !features.deliveryLocalityCheck ? <div className={styles.card}>
                    <h2>Delivery checks are coming soon</h2>
                    <p>You can browse the menu and order for pickup today.</p>
                    <Link href="/menu">Explore the menu &rarr;</Link>
                </div> : recheckingAccount ? <p role="status" className={styles.result}>Checking your customer session...</p>
                    : <div className={styles.grid}>
                    {modernDelivery && !locationOnly && !scheduleOnly && cart.items.length > 0 && <section className={styles.card} aria-label="Your cart">
                        {(locationConfirmed || reviewedDestination) && <div className={styles.arrivalCard}>
                            <strong>{displayedArrival ? accepted && !priceExpired ? "Confirmed estimate" : "Estimated arrival" : pending ? "Checking delivery…" : "Deliver to"}</strong>
                            {displayedArrival && <span>{formatArrivalWindow(displayedArrival)} IST</span>}
                            <span>{addressLine || locality}</span>
                            <Link href="/delivery/check?location=1&from=checkout">Change address</Link>
                        </div>}
                        <h2>Items in your cart</h2>
                        <ul className={styles.cartLines}>{cart.items.map(item=>{
                            const line = confirmedByProduct.get(item.product.id);
                            const estimate = cartLineEstimate(item);
                            const amount = line?.subtotal;
                            const changed = amount != null && Math.round(Number(amount)*100) !== Math.round(estimate*100);
                            return <li key={item.product.id}>
                            <div className={styles.cartItemInfo}>{item.product.imageUrl && !failedCartPhotos.includes(item.product.imageUrl) && <span className={styles.cartPhoto}><Image src={item.product.imageUrl} alt="" fill sizes="56px" onError={()=>setFailedCartPhotos(current=>[...current,item.product.imageUrl!])}/></span>}<div><strong>{item.product.name}</strong><p>{item.product.saleMode === "WEIGHT" ? `${item.weightGrams} g` : `${item.quantity} ×`}{amount != null ? ` · ₹${amount}` : !confirmedLines ? ` · ₹${estimate.toFixed(2)} (est.)` : ""}
                                {changed && <span> · Price updated</span>}
                                {quote?.unavailableProductIds?.includes(item.product.id) && " · Unavailable for delivery"}</p></div></div>
                            <div className={styles.cartActions}>
                                <button type="button" className={styles.outline} disabled={cartEditPending || checkoutPending || !!recovery || !!cart.meals?.length}
                                    aria-label={`Reduce ${item.product.name}`} onClick={()=>{if(!cartEditBusy.current && !checkoutBusy.current && !checkoutAttempt.current && getCartSnapshot()===cart.snapshot && cart.branchId)cart.decreaseQuantity(item.product.id,cart.branchId);}}>−</button>
                                <button type="button" className={styles.outline} disabled={cartEditPending || checkoutPending || !!recovery || !!cart.meals?.length || !hasWindows || !selectedArrival || windowExpired || dateOutOfRange}
                                    aria-label={`Increase ${item.product.name}`} onClick={()=>void increaseDeliveryItem(item.product.id)}>+</button>
                                <button type="button" className={styles.outline} disabled={cartEditPending || checkoutPending || !!recovery || !!cart.meals?.length}
                                    aria-label={`Remove ${item.product.name}`} onClick={()=>{if(!cartEditBusy.current && !checkoutBusy.current && !checkoutAttempt.current)cart.removeItem(item.product.id,cart.snapshot);}}>Remove</button>
                            </div>
                        </li>;})}</ul>
                        <Link className={styles.back} href="/menu">Add more items</Link>
                        {!accepted && <div className={styles.bill}>
                            <h3>Bill details</h3><div><span>Items (estimated)</span><strong>₹{(quote?.priceEstimate?.subtotal ?? cart.subtotal).toFixed(2)}</strong></div>
                            {displayedArrival && quote?.priceEstimate && <>
                                <div><span>Estimated delivery fee</span><strong>₹{quote.priceEstimate.deliveryFee.toFixed(2)}</strong></div>
                                <div><span>Estimated total before tax and payment fees</span><strong>₹{(quote.priceEstimate.subtotal+quote.priceEstimate.deliveryFee).toFixed(2)}</strong></div>
                            </>}
                            <p className={styles.hint}>{displayedArrival && quote?.priceEstimate ? "Final taxes, fees and total are confirmed before payment." : "Delivery fee and final total will be calculated automatically."}</p>
                        </div>}
                    </section>}
                    {modernDelivery && !locationOnly && !scheduleOnly && !cart.items.length && !recovery && <section className={styles.card}>
                        <h2>Your cart is empty</h2><Link className={styles.back} href="/menu">Browse menu</Link>
                    </section>}
                    <section className={styles.card} aria-labelledby="manual-location" hidden={reviewedDestination || (modernDelivery && !scheduleOnly && !locationOnly && locationConfirmed && !!selectedArrival && showCheckout && !alternative && message==="Delivery estimate ready.")}>
                        {chooseLocationFirst && mapOpen && !modernDelivery && <div className={styles.pickerMap}>{locationMap}</div>}
                        <h2 id="manual-location">{locationConfirmed ? "Delivery details" : "Where should we deliver?"}</h2>
                        {locationConfirmed && !modernDelivery && <div className={styles.addressSummary}>
                            <div><strong>Deliver to</strong><span>{addressLine || locality}{addressLine && locality ? ` · ${locality}` : ""}</span></div>
                            <Link className={styles.back} href="/delivery/check?location=1">Change location</Link>
                        </div>}
                        {locationConfirmed && modernDelivery ? <div className={styles.addressSummary}>
                            <div><strong>Deliver to</strong><span>{addressLine || locality}{addressLine && locality ? ` · ${locality}` : ""}</span></div>
                            <Link className={styles.back} href="/delivery/check?location=1">Change location</Link>
                        </div> : <>
                        {savedAddresses.length > 0 && modernDelivery && <fieldset className={styles.savedAddressList}>
                            <legend>Use a saved address</legend>
                            {savedAddresses.map(address => <button key={address.id} type="button" aria-pressed={savedId === address.id}
                                disabled={savingPin || pending || checkoutPending || switching} onClick={() => chooseSavedAddress(address.id)}>
                                <span><strong>{address.label}</strong><small>{address.addressLine} · {address.locality} · {address.postalCode}</small></span>
                                <span aria-hidden="true" className={styles.addressIndicator}>{savedId === address.id ? "✓" : "›"}</span>
                            </button>)}
                            <button type="button" className={styles.outline} disabled={savingPin || pending || checkoutPending || switching} onClick={() => {
                                locationRestoreHandled.current = true; clearCustomerAddress(); setMapOpen(false); setDetailsOpen(true);
                            }}>Add new address</button>
                        </fieldset>}
                        {savedAddresses.length > 0 && !modernDelivery && <>
                            <label htmlFor="delivery-saved-address">Use a saved address</label>
                            <select id="delivery-saved-address" value={savedId ?? ""} disabled={savingPin} onChange={event => {if (event.target.value) chooseSavedAddress(Number(event.target.value)); else {locationRestoreHandled.current = true; clearCustomerAddress();}}}>
                                <option value="">Choose an address</option>
                                {savedAddresses.map(address => <option value={address.id} key={address.id}>{address.label} · {address.locality}</option>)}
                            </select>
                        </>}
                        {features.deliveryAddressBoundaries && <div className={styles.locationOptions}>
                            {modernDelivery && !devicePoint && <p className={styles.hint}>Choose the doorstep or entrance. We’ll check whether we can deliver there.</p>}
                            <div className={styles.actions}>
                                <button type="button" className={styles.mapAction} aria-expanded={mapOpen} disabled={savingPin || pending || (mapOpen && pinNeedsConfirmation)}
                                    onClick={() => setMapOpen(!mapOpen)}>{mapOpen ? "Close map" : pinNeedsConfirmation ? "Review map pin" : "Choose on map"}</button>
                                <button type="button" className={styles.outline} disabled={savingPin || pending || checkoutPending || switching || locationState === "locating"} onClick={useLocation}>
                                    {locationState === "locating" ? "Finding location..." : "Use my location"}
                                </button>
                            </div>
                            {locationState === "unavailable" && <p role="status">Location is unavailable or permission was declined. Choose the delivery spot on the map.</p>}
                            {mapOpen && (!chooseLocationFirst || modernDelivery) && <div className={chooseLocationFirst ? styles.inlinePickerMap : undefined}>{locationMap}</div>}
                            {mapOpen && devicePoint && <button type="button" className={chooseLocationFirst ? `${styles.action} ${styles.confirmPin}` : styles.outline}
                                disabled={savingPin || locationState === "locating" || !canConfirmPin}
                                onClick={() => {if (!canConfirmPin) return; confirmedAddress.current = confirmedAddress.current || (addressLine.trim() && locality.trim() && /^\d{6}$/.test(postalCode))
                                    ? {...confirmedAddress.current, ...((confirmedAddress.current?.addressLine !== undefined || addressLine.trim()) ? {addressLine} : {}),
                                        ...((confirmedAddress.current?.locality !== undefined || locality.trim()) ? {locality} : {}),
                                        ...((confirmedAddress.current?.postalCode !== undefined || postalCode.trim()) ? {postalCode} : {})} : null; setPinRevision(value=>value+1);setPinNeedsConfirmation(false); setMapOpen(false); setDetailsOpen(true); setLocationState("received"); setMessage("");}}>Confirm delivery location</button>}
                            {devicePoint && <p role="status" className={styles.locationStatus}>{pinNeedsConfirmation ? "Delivery pin placed. Confirm its position." : "Delivery location selected."}</p>}
                            {pinNeedsConfirmation && gpsAccuracy !== null && <p role="status" className={styles.hint}>
                                GPS accuracy: approximately {gpsAccuracy} m. {gpsAccuracy > 50 ? "This location may be inaccurate. Zoom in and move the pin to the exact entrance." : "Check the pin is at the correct entrance."}
                            </p>}
                            {pinNeedsConfirmation && locationState !== "locating" && <p className={styles.hint}>{!mapOpen ? "Review the map pin to confirm the updated address."
                                : canConfirmPin ? "Check the pin on the map and confirm your delivery location."
                                : "Wait for the street map to load and keep the pin in view before confirming."}</p>}
                            {devicePoint && savedId !== null && savedAddresses.some(address => address.id === savedId
                                && address.addressLine === addressLine && address.locality === locality && address.postalCode === postalCode
                                && (address.latitude !== devicePoint.latitude || address.longitude !== devicePoint.longitude))
                                && <button type="button" className={styles.outline} disabled={savingPin || locationState === "locating" || pinNeedsConfirmation}
                                    onClick={() => void savePinForAddress()}>{savingPin ? "Saving location…" : "Save pin to this address"}</button>}
                            {pinFeedback && <p role="status" className={styles.hint}>{pinFeedback}</p>}
                            {!detailsOpen && <button type="button" className={styles.textAction} onClick={() => {
                                locationRestoreHandled.current = true;
                                // Entering manually supersedes a pending GPS lookup. Keep an existing
                                // unconfirmed pin visible until the customer explicitly confirms it.
                                gpsRequest.current++;
                                if (locationState === "locating") setLocationState(devicePoint ? "received" : "idle");
                                setDetailsOpen(true);
                                if (chooseLocationFirst && !pinNeedsConfirmation) setMapOpen(false);
                            }}>{chooseLocationFirst ? "Enter address manually" : "Enter address details"}</button>}
                        </div>}
                        </>}
                        <form id="delivery-availability-form" ref={dateForm} onSubmit={submit} hidden={features.deliveryAddressBoundaries && (!detailsOpen || (chooseLocationFirst && mapOpen))}>
                            {hideSavedFields && !locationConfirmed && <div className={styles.addressSummary}>
                                <div><strong>{addressLine}</strong><span>{locality} · {postalCode}</span></div>
                                <button type="button" className={styles.outline} onClick={() => setEditSavedDetails(true)}>Edit details</button>
                            </div>}
                            {!hideSavedFields && <h3 className={styles.detailsHeading}>{chooseLocationFirst
                                ? "Address details" : locationConfirmed ? "Delivery date" : "Address and delivery date"}</h3>}
                            {chooseLocationFirst && <div className={styles.addressFields} hidden={hideSavedFields}>
                                <label htmlFor="browse-delivery-address">House, street or landmark</label>
                                <input id="browse-delivery-address" autoComplete="street-address" value={addressLine} disabled={savingPin}
                                       onChange={event => {setAddressLine(event.target.value); editDestination("addressLine",event.target.value);}}
                                       minLength={2} maxLength={300} required />
                                {currentAddressOwner && features.customerAccountHub && savedId === null && <>
                                    <label htmlFor="browse-address-label">Save for next time (optional)</label>
                                    <input id="browse-address-label" value={addressLabel} maxLength={40} placeholder="e.g. Home" disabled={savingPin}
                                           onChange={event => {setAddressLabel(event.target.value); invalidateArea();}} />
                                </>}
                            </div>}
                            <div className={styles.addressFields} hidden={locationConfirmed || hideSavedFields}>
                            <label htmlFor="delivery-locality">Locality or neighbourhood</label>
                            <input id="delivery-locality" name="locality" autoComplete="address-level3" value={locality} disabled={savingPin}
                                   onChange={event => {setLocality(event.target.value); editDestination("locality",event.target.value);}}
                                   minLength={2} maxLength={120} required placeholder="e.g. Hazratganj" />
                            {features.deliveryZones && <><label htmlFor="delivery-postal-code">Six-digit PIN code</label>
                                <input id="delivery-postal-code" name="postalCode" inputMode="numeric" autoComplete="postal-code"
                                       value={postalCode} disabled={savingPin} onChange={event => {setPostalCode(event.target.value); editDestination("postalCode",event.target.value);}}
                                       pattern="[0-9]{6}" required placeholder="e.g. 226001" /></>}
                            </div>
                            {!chooseLocationFirst && (scheduleOnly || (!modernDelivery && (!locationConfirmed || dateOutOfRange))) && features.deliveryCapacity && (cart.items.length > 0 || (modernDelivery && scheduleOnly)) && <><label htmlFor="delivery-service-date">Delivery date (IST)</label>
                                {modernDelivery && <div className={styles.dateChoices} aria-label="Quick delivery dates">
                                    {[{date:features.today,label:"Today"},{date:businessDateOffset(1,new Date(features.today+"T12:00:00+05:30")),label:"Tomorrow"}]
                                    .filter(day=>day.date<=businessDateOffset(deliverySchedulingDays(features))).map(day=><button key={day.date} type="button" className={styles.outline} aria-pressed={(serviceDate||features.today)===day.date}
                                        onClick={()=>{if((serviceDate||features.today)!==day.date){setServiceDate(day.date);setArrivalTime(suggestedDeliveryTime(day.date));invalidateArea();setMessage("");}}}>{day.label}</button>)}
                                </div>}

                                <input id="delivery-service-date" name="serviceDate" type="date" value={serviceDate || features.today}
                                       min={features.today} max={businessDateOffset(deliverySchedulingDays(features))}
                                       onChange={event => {setServiceDate(event.target.value); setArrivalTime(suggestedDeliveryTime(event.target.value)); invalidateArea();}} required />
</>}
                            {locationConfirmed && !scheduleOnly && !modernDelivery && <Link className={styles.back} href="/delivery/check?schedule=1">
                                {dateOutOfRange ? "Choose a new delivery time" : getDeliveryLocationDraft()?.schedule?.label ?? "Schedule for later"}
                            </Link>}
                            {scheduleOnly && modernDelivery && <><label htmlFor="delivery-arrival-time">Preferred arrival time (IST)</label><input id="delivery-arrival-time" type="time" required value={arrivalTime} onChange={event=>{setArrivalTime(event.target.value);invalidateArea();setMessage("");}}/>
                                <p className={styles.hint}>Your actual arrival estimate is confirmed at checkout.</p>
                                <button type="submit" value="asap" formNoValidate className={styles.outline}
                                    disabled={!identityChecked || recheckingAccount || savingPin || pinNeedsConfirmation || locationState === "locating"}>As soon as possible</button></>}

                            {scheduleOnly && !modernDelivery && !cart.items.length && <p>Add items from the menu to see bookable delivery times.</p>}
                            <button type="submit" hidden={modernDelivery && !scheduleOnly && !chooseLocationFirst && showCheckout} disabled={pending || cartEditPending || savingPin || locationState === "locating" || pinNeedsConfirmation || (scheduleOnly && !modernDelivery && !cart.items.length) || (chooseLocationFirst && !identityChecked)} className={styles.action} aria-busy={savingPin || pending}>{savingPin ? "Saving location…" : pending ? "Checking delivery availability…" : chooseLocationFirst ? (!devicePoint && currentAddressOwner && addressLabel.trim() && savedId === null ? "Save address" : "Use this location") : scheduleOnly && modernDelivery ? "Show menu" : modernDelivery ? "Check delivery estimate" : locationConfirmed ? "See delivery times" : "Check area"} <span aria-hidden="true" className={pending || savingPin ? styles.locationSpinner : undefined}>{pending || savingPin ? "" : "→"}</span></button>
                            {chooseLocationFirst && pending && <p role="status" className={styles.hint}>Checking delivery availability for your address…</p>}
                            {scheduleOnly && modernDelivery && quote && !chooseLiveDeliveryWindow(quote,{date:serviceDate||features.today,time:arrivalTime,branchId:branch?.id??0}) && <button type="submit" value="browse-anyway" disabled={pending} className={styles.outline}>Browse available dishes instead</button>}
                            {scheduleOnly && modernDelivery && asapBrowseOffered && <div className={styles.recoveryLinks}>
                                <p className={styles.hint}>Browse items available for immediate delivery. Your existing cart will be kept for review.</p>
                                <button type="submit" value="browse-asap" formNoValidate disabled={pending || savingPin || pinNeedsConfirmation || !identityChecked || recheckingAccount || locationState === "locating"} className={styles.action}>Browse available items</button>
                                {getDeliveryLocationDraft()?.arrivalPreference && <Link href="/menu" className={styles.back}>Keep scheduled delivery</Link>}
                            </div>}
                            {chooseLocationFirst && identityChecked && !savingPin && locationSaveFailure !== null && <>
                                <p role="status" className={styles.hint}>We couldn’t save this location for next time. You can try again or use it for this order.</p>
                                <button type="submit" value="skip-location-save" disabled={pending || locationState === "locating" || pinNeedsConfirmation} className={styles.outline}>Continue without saving</button>
                            </>}
                        </form>
                        {chooseLocationFirst && locationAvailability && devicePoint && <div className={styles.recoveryLinks}>
                            {locationAvailability.covered && !locationAvailability.availableNow && !locationAvailability.menuCheckRequired && locationAvailability.reason !== "PAUSED" && locationAvailability.reason !== "PRICING_UNAVAILABLE" && locationAvailability.reason !== "ZONE_SETUP_REQUIRED" && <button type="button" className={styles.outline} disabled={pending || savingPin || pinNeedsConfirmation} onClick={()=>{
                                if (!identityChecked || recheckingAccount || recheckOnForeground.current || pinNeedsConfirmation) return;
                                if (locationAvailability.branch && locationAvailability.branch.id !== branch?.id) saveBranch(locationAvailability.branch);
                                const owner=observedPhone.current ?? undefined;
                                const arrivalPreference=rebindDeliveryPreference(getDeliveryLocationDraft(),owner,locationAvailability.branch?.id??branch?.id);
                                setDeliveryLocationDraft({owner, locality:locality.trim(),postalCode,addressLine:addressLine.trim(),point:devicePoint,arrivalPreference});
                                router.push("/delivery/check?schedule=1");
                            }}>{getDeliveryLocationDraft()?.arrivalPreference ? "Choose another delivery time" : "Schedule for later"}</button>}
                            {!locationAvailability.availableNow && <Link href="/menu" className={styles.back} onClick={()=>{invalidateArea();setDeliveryLocationDraft(undefined);}}>Switch to pickup</Link>}
                        </div>}
                        {(message || deliveryRecovery) && <div className={deliveryRecovery || (chooseLocationFirst && message === "Delivery is temporarily unavailable. Your location is still selected. Please try again shortly.") || locationAvailability && !locationAvailability.availableNow && !locationAvailability.menuCheckRequired ? styles.unavailable : styles.result}>
                            <p role="status">{dateOutOfRange && deliveryRecovery ? "Your scheduled delivery time is no longer available." : message}</p>
                            {(scheduleOnly && modernDelivery && message || chooseLocationFirst && !locationAvailability && message === "Delivery is temporarily unavailable. Your location is still selected. Please try again shortly.") && <Link className={styles.back} href="/menu" onClick={()=>{invalidateArea();setDeliveryLocationDraft(undefined);}}>Switch to pickup · keep cart</Link>}
                            {pricingRejection && !deliveryRecovery && <div className={styles.recoveryLinks}>
                                <Link className={styles.back} href="/menu">Add more items</Link>
                                <Link className={styles.back} href="/menu" onClick={()=>{invalidateArea();setDeliveryLocationDraft(undefined);}}>Switch to pickup · keep cart</Link>
                            </div>}
                            {deliveryRecovery && <div className={styles.recoveryLinks}>
                                {preference && <button type="submit" form="delivery-availability-form" value="asap" formNoValidate className={styles.action} disabled={!identityChecked || pending || checkoutPending || recheckingAccount || pinNeedsConfirmation}>Deliver as soon as possible</button>}
                                {asapBrowseOffered && <><p className={styles.hint}>Browse items available for immediate delivery. Your existing cart will be kept for review.</p>
                                    <button type="submit" form="delivery-availability-form" value="browse-asap" formNoValidate className={styles.outline} disabled={pending || checkoutPending || !identityChecked || recheckingAccount || pinNeedsConfirmation}>Browse available items</button>
                                    <Link href="/menu" className={styles.back}>Keep scheduled delivery</Link></>}
                                {features.deliveryCapacity && cart.items.length>0 && <Link className={styles.outline} href="/delivery/check?schedule=1">Try another time</Link>}
                                <Link className={styles.back} href="/delivery/check?location=1">Change delivery address</Link>
                                <Link className={styles.back} href="/menu" onClick={()=>{invalidateArea();setDeliveryLocationDraft(undefined);}}>Switch to pickup · keep cart</Link>
                            </div>}
                        </div>}
                        {alternative && quote && alternative.request.branchId === cart.branchId &&
                            alternative.fingerprint === createCartFingerprint(cart.items) && !recovery &&
                            <div className={styles.result}>
                                <strong>Recommended delivery from {alternative.option.branchName}</strong>
                                <p>{alternative.option.window.startsAt.slice(0, 5)}–{alternative.option.window.endsAt.slice(0, 5)} IST
                                    · ₹{alternative.option.deliveryFee} delivery
                                    {alternative.option.minimum > 0 && ` · ₹${alternative.option.minimum} minimum`}</p>
                                <button type="button" className={styles.action} disabled={switching || checkoutPending}
                                    onClick={() => void confirmDeliveryBranch()}>{switching ? "Changing branch…" : "Use this branch and keep my cart"}</button>
                            </div>}
                        {!showCheckout && quote?.pickup && <div className={styles.notice}>
                            <strong>{modernDelivery ? "Pickup is also available at" : "Pickup at"} {quote.pickup.branchName}</strong>
                            {quote.pickup.openingTime && quote.pickup.closingTime && <p>Branch hours {quote.pickup.openingTime.slice(0, 5)}–{quote.pickup.closingTime.slice(0, 5)} IST</p>}
                            <Link href={`/branches/${quote.pickup.branchId}`}>See pickup branch</Link>
                        </div>}
                        {showCheckout && !modernDelivery && <a className={styles.back} href="#delivery-checkout">{modernDelivery ? "Continue to checkout" : "Choose a delivery window"} &rarr;</a>}
                        {!!quote?.unavailableProductIds?.length && <div className={styles.notice}>
                            <strong><T text="Unavailable for delivery"/></strong>
                            <ul>{cart.items.filter(item => quote.unavailableProductIds?.includes(item.product.id))
                                .map(item => <li key={item.product.id}>{item.product.name}</li>)}</ul>
                            {modernDelivery ? <p>Remove unavailable items in your cart above.</p> : <Link href="/cart"><T text="Review cart"/></Link>}
                        </div>}
                        {scheduleOnly && !modernDelivery && hasWindows && quote && <div className={styles.windows}>
                            {quote.provisionalWindows.map(window => <button key={window.id} className={styles.outline}
                                type="button" disabled={!identityChecked} onClick={() => keepSchedule(window)}>
                                {window.startsAt.slice(0, 5)}–{window.endsAt.slice(0, 5)} IST
                            </button>)}
                        </div>}
                        {!hasWindows && quote && quote.provisionalWindows.length > 0 && <div className={styles.result}>
                            <strong>Configured rider windows (IST)</strong>
                            <ul>{quote.provisionalWindows.map(window => <li key={window.id}>
                                {window.serviceDate} · {window.startsAt.slice(0, 5)}–{window.endsAt.slice(0, 5)}
                            </li>)}</ul>
                            <p>These times are provisional. A rider and stock are held only after you confirm an available price.</p>
                        </div>}
                    </section>
                    {showCheckout && quote &&
                        <section className={`${styles.card} ${styles.checkout}`} aria-labelledby="delivery-checkout">
                            <h2 id="delivery-checkout">{modernDelivery?"Delivery & contact":"Choose a window, then review the price."}</h2>
                            {!modernDelivery && quote.road && <p>{modernDelivery&&"Prepared by "}<strong>{quote.road.branchName}</strong>
                                {quote.road.minimum > 0 && ` · ₹${quote.road.minimum} minimum order`}</p>}
                            {!modernDelivery && <p>Rider windows remain provisional until your order is created. All times are IST.</p>}
                            {!recoveryNeedsIdentity && <CustomerIdentityPanel authoritativeSession={identity} key={`${identityRevision}:${quoteIdentityRevision}`} mode="checkout" compactVerified={modernDelivery}
                                onSessionChange={onIdentity} onVerificationBusyChange={reportVerificationBusy} onVerified={modernDelivery ? completeDeliveryVerification : undefined} onGuestCheckoutChange={setGuestAllowed} />}
                            {modernDelivery && identity?.authenticated && contactComplete && !contactEditing && <div className={styles.contactSummary}>
                                <div><strong>{customerName}</strong><span>Phone verified · {customerPhone.slice(-4).padStart(10,"•")}</span></div>
                                <button type="button" className={styles.outline} onClick={()=>setContactEditing(true)} disabled={checkoutPending || !!recovery}>Edit</button>
                            </div>}
                            <form ref={priceForm} onSubmit={reviewPrice} hidden={!identityChecked}>
                                {modernDelivery && selectedArrival ? null : <fieldset className={styles.windows}>
                                    <legend>Available windows</legend>
                                    {quote.provisionalWindows.map(window => <label key={window.id} className={styles.window}>
                                        <input type="radio" name="delivery-window" value={window.id}
                                               checked={selectedWindowId === window.id}
                                               onChange={() => {setSelectedWindowId(window.id); invalidatePrice();}}
                                               required />
                                        <span>{window.serviceDate} · {window.startsAt.slice(0, 5)}–{window.endsAt.slice(0, 5)} IST</span>
                                    </label>)}
                                </fieldset>}
                                <div className={styles.contactFields} hidden={modernDelivery && contactComplete && !contactEditing && !!identity?.authenticated}>
                                {modernDelivery ? <div className={styles.addressSummary}>
                                    <div><strong>Delivery address</strong><span>{addressLine || "Choose your delivery address"}</span></div>
                                    <Link className={styles.back} href="/delivery/check?location=1&from=checkout">Edit delivery address</Link>
                                </div> : <>
                                    <label htmlFor="delivery-address">Full delivery address</label>
                                    <input id="delivery-address" autoComplete="street-address" value={addressLine} required minLength={2} maxLength={300}
                                           onChange={event => {setAddressLine(event.target.value); editDestination("addressLine",event.target.value,true);}}
                                           placeholder="House or flat number, street and landmark" />
                                </>}
                                <label htmlFor="delivery-name"><T text="Your name" /></label>
                                <input id="delivery-name" autoComplete="name" value={customerName} required minLength={2} maxLength={150}
                                       onChange={event => {setCustomerName(event.target.value); invalidatePrice();}} />
                                <label htmlFor="delivery-phone">Indian mobile number</label>
                                <input id="delivery-phone" type="tel" inputMode="tel" autoComplete="tel" value={customerPhone} readOnly={!guestAllowed || (modernDelivery && !!identity?.authenticated)}
                                       onChange={event => {setCustomerPhone(event.target.value); invalidatePrice();}}
                                       required placeholder="10-digit mobile number" />
                                {modernDelivery && contactEditing && <button type="button" className={styles.outline} disabled={!contactComplete || checkoutPending} onClick={()=>setContactEditing(false)}>Save details</button>}
                                </div>
                                <button type="submit" hidden={modernDelivery} disabled={!identityChecked || recheckingAccount || cartEditPending || checkoutPending || pinNeedsConfirmation || (!guestAllowed && !identity?.authenticated)} className={styles.action}>
                                    {checkoutPending ? "Checking current price..." : "Review delivery price"} <span aria-hidden="true">&rarr;</span>
                                </button>
                            </form>
                            {modernDelivery && !accepted && <div className={styles.priceStatus} role="status">
                                {cartEditPending ? "Checking your cart…" : checkoutPending ? "Calculating your total…" : contactComplete && (identity?.authenticated || guestAllowed) ? "Your total will be checked automatically." : "Confirm your contact details to see the final total."}
                                {!checkoutPending && checkoutMessage && contactComplete && <button type="button" className={styles.outline} onClick={()=>setPriceRetry(value=>value+1)}>Try again</button>}
                            </div>}
                            {checkoutMessage && <p role="alert" className={styles.result}>{checkoutMessage}</p>}
                            {accepted && !priceExpired && <div className={styles.price} aria-live="polite">
                                {modernDelivery?<h3 className={styles.priceHeading}>Bill details</h3>:<p className={styles.step}>YOUR PRICE / {accepted.quote.currency}</p>}
                                {(!modernDelivery || needsLegacyPriceBreakdown) && <ul aria-label="Confirmed item totals including food tax">{accepted.quote.items.map((item, index) => <li key={index}>
                                    <span>{item.productName}</span><strong>₹{item.totalAmount}</strong>
                                </li>)}</ul>}
                                <div className={styles.total}><span>Food before tax</span><strong>₹{accepted.quote.subtotal}</strong></div>
                                <div className={styles.total}><span>Food tax</span><strong>₹{accepted.quote.taxAmount}</strong></div>
                                <div className={styles.total}><span>Delivery fee</span><strong>₹{accepted.quote.deliveryFee}</strong></div>
                                {Number(accepted.quote.paymentFee??0)>0&&<div className={styles.total}><span>Online payment fee ({accepted.quote.paymentFeeRate}%, tax included)</span><strong>₹{accepted.quote.paymentFee}</strong></div>}
                                <div className={styles.total}><span>Total including tax and delivery</span><strong>₹{accepted.quote.totalAmount}</strong></div>
                                {!modernDelivery && <p>Price valid until {new Intl.DateTimeFormat("en-IN", {timeZone: "Asia/Kolkata", hour: "numeric", minute: "2-digit"})
                                    .format(new Date(accepted.quote.expiresAt))} IST. The final amount is checked again when you place the order.</p>}
                                {modernDelivery ? <div className={styles.paymentDock}>
                                    <div><span>Total to pay</span><strong>₹{accepted.quote.totalAmount}</strong></div>
                                    <button type="button" onClick={placeOrder} className={styles.action} disabled={!identityChecked || recheckingAccount || contactEditing || cartEditPending || checkoutPending || !!recovery || (!guestAllowed && !identity?.authenticated)}>
                                        {checkoutPending ? "Preparing payment…" : "Confirm address & pay"}
                                    </button>
                                </div> : <button type="button" className={styles.action} onClick={placeOrder} disabled={!identityChecked || recheckingAccount || cartEditPending || checkoutPending || pinNeedsConfirmation || (!guestAllowed && !identity?.authenticated)}>
                                    {checkoutPending ? "Reserving delivery..." : "Confirm delivery and continue to payment"}
                                </button>}
                            </div>}
                        </section>}
                </div>}
            </div>
        </div>;
    return locationOnly ? flow : <AppShell showSocialPopup={false} hideFooter={modernDelivery}>
        <FulfillmentNavigation mode="delivery" available />
        {flow}
    </AppShell>;
}
