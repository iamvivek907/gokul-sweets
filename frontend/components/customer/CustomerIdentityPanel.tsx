"use client";
import {logoutCustomerWithAlerts} from "@/lib/customerPushRegistration";
import {useSelectedBranch} from "@/hooks/useSelectedBranch";
import BrandLoading from "@/components/common/BrandLoading";
import {notifyCustomerIdentityChanged} from "@/lib/customerIdentityEvents";
import {pwaInstall} from "@/lib/pwaInstall";
import {T,useTranslation} from "@/lib/language";

import {useEffect, useImperativeHandle, useRef, useState, type Ref} from "react";
import {apiClient} from "@/services/apiClient";
import {ApiError} from "@/services/apiClient";
import {proofFromWidget} from "@/lib/msg91Proof";
import {MSG91_WIDGET_ID, MSG91_WIDGET_TOKEN} from "@/lib/constants";
import Link from "next/link";
import LogoutConfirmation from "./LogoutConfirmation";

const widgetId = MSG91_WIDGET_ID;
const widgetToken = MSG91_WIDGET_TOKEN;
const scriptUrl = "https://verify.msg91.com/otp-provider.js";

type Msg91Window = Window & {initSendOTP?: (configuration: {
    widgetId: string;
    tokenAuth: string;
    success: (result: unknown) => void;
    failure: () => void;
}) => void};

export type PhoneVerificationAction = {start: () => void; available: boolean};

export type CustomerSession = {authenticated: boolean; phone?: string; name?: string; checkoutScope?: string};

let widgetLoad:Promise<Msg91Window>|null=null;
async function loadWidget(): Promise<Msg91Window> {
    const sdk=window as Msg91Window;
    if(sdk.initSendOTP)return sdk;
    if(widgetLoad)return widgetLoad;
    widgetLoad=new Promise<Msg91Window>((resolve,reject)=>{
        const existing=document.querySelector<HTMLScriptElement>(`script[src="${scriptUrl}"]`);
        const script=existing??document.createElement("script");
        const cleanup=()=>{clearTimeout(timer);script.removeEventListener("load",loaded);script.removeEventListener("error",failed);};
        const failed=()=>{cleanup();script.remove();reject(new Error("Widget unavailable"));};
        const loaded=()=>{if(!sdk.initSendOTP){failed();return;}cleanup();resolve(sdk);};
        const timer=setTimeout(failed,10000);
        script.addEventListener("load",loaded,{once:true});script.addEventListener("error",failed,{once:true});
        if(!existing){script.src=scriptUrl;script.async=true;document.head.appendChild(script);}
    }).catch(error=>{widgetLoad=null;throw error;});
    return widgetLoad;
}

export default function CustomerIdentityPanel({mode = "profile", compactVerified = false, onSessionChange, onVerified, onGuestCheckoutChange,sessionRevision=0,verificationRef,onVerificationBusyChange, authoritativeSession}: {
    compactVerified?: boolean;
    verificationRef?: Ref<PhoneVerificationAction>;
    onVerificationBusyChange?: (busy: boolean) => void;
    sessionRevision?: number;
    mode?: "profile" | "checkout" | "occasion" | "mobileCheckout";
    onSessionChange?: (session: CustomerSession) => void;
    /** Checkout owns session reads; this panel only fetches configuration and handles explicit actions. */
    authoritativeSession?: CustomerSession | null;
    /** Optional explicit verification handoff; the caller must publish identity invalidation. */
    onVerified?: (session: CustomerSession) => void;
    onGuestCheckoutChange?: (allowed: boolean) => void;
}) {
    const translate = useTranslation();
    const {branch}=useSelectedBranch();
    const branchHelp=branch?.phone?<a className="verification-branch-help" href={`tel:${branch.phone.replace(/[^+\d]/g,"")}`}><T text="Call branch"/> · {branch.name}</a>:null;
    const [availability, setAvailability] = useState<"loading" | "ready" | "disabled" | "error">(
        "loading");
    const [localSession, setSession] = useState<CustomerSession>({authenticated: false});
    const controlled = authoritativeSession !== undefined;
    const session = controlled ? authoritativeSession ?? {authenticated: false} : localSession;
    const [guestAllowed, setGuestAllowed] = useState(true);
    const [revision, setRevision] = useState(0);
    const [logoutOpen, setLogoutOpen] = useState(false);
    const [busy, setBusy] = useState(false);
    const [promptDismissed, setPromptDismissed] = useState(false);
    const promptButton = useRef<HTMLButtonElement>(null);
    const [error, setError] = useState<string | null>(null);
    const [nameDraft, setNameDraft] = useState("");
    const [nameError, setNameError] = useState<string | null>(null);
    const alive = useRef(true);
    const verification = useRef<AbortController|null>(null);
    const verificationTimer = useRef<ReturnType<typeof setTimeout>|null>(null);
    useEffect(() => () => {verification.current?.abort();if(verificationTimer.current)clearTimeout(verificationTimer.current);}, []);
    const exchanging = useRef(false);

    useEffect(() => {
        alive.current = true;
        const controller = new AbortController();
        const current = () => !controller.signal.aborted && alive.current;
        const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(5000)]);
        void (async () => {
            try {
                const [configuration, identity] = await Promise.allSettled([
                    apiClient<{enabled: boolean; guestCheckoutEnabled?: boolean}>("/api/storefront/customer-identity", {signal}),
                    controlled ? Promise.resolve(null) : apiClient<CustomerSession>("/api/customer/identity/me", {credentials: "include", signal})
                ]);
                if (configuration.status === "rejected") throw configuration.reason;
                const config = configuration.value;
                if (!current()) return;
                setGuestAllowed(config.guestCheckoutEnabled !== false);
                onGuestCheckoutChange?.(config.guestCheckoutEnabled !== false);
                if (!config.enabled) {setAvailability("disabled"); if (!controlled) onSessionChange?.({authenticated: false}); return;}
                if (identity.status === "rejected") throw identity.reason;
                const result = identity.value;
                if (current()) {
                    if (!controlled && result) {setSession(result); setNameDraft(result.name ?? ""); onSessionChange?.(result);}
                    setAvailability("ready");
                }
            } catch {
                if (current()) {setAvailability("error"); setGuestAllowed(false); onGuestCheckoutChange?.(false); setSession({authenticated: false}); if (!controlled) onSessionChange?.({authenticated: false});}
            }
        })();
        return () => {controller.abort(); alive.current = false;};
    }, [onSessionChange, onGuestCheckoutChange, revision,sessionRevision, controlled]);

    useEffect(() => {
        if (mode !== "checkout" || availability !== "ready" || session.authenticated || promptDismissed) return;
        promptButton.current?.focus();
        function onEscape(event: KeyboardEvent) {
            if (event.key === "Escape") setPromptDismissed(true);
        }
        window.addEventListener("keydown", onEscape);
        return () => window.removeEventListener("keydown", onEscape);
    }, [mode, availability, session.authenticated, promptDismissed]);

    const installBlocker = useRef({});
    useEffect(() => {
        const source = installBlocker.current;
        pwaInstall.blockPromotion(source, busy);
        return () => pwaInstall.blockPromotion(source, false);
    }, [busy]);

    useImperativeHandle(verificationRef, () => ({start: () => {void start();}, available: availability === "ready" && !!widgetId && !!widgetToken && !busy}));
    useEffect(() => {onVerificationBusyChange?.(busy);}, [busy,onVerificationBusyChange]);

    if (availability === "loading" && mode === "mobileCheckout") return <section className="mobile-checkout-section mobile-phone-entry" aria-label={translate("Phone verification")} aria-busy="true"><h2><T text="Phone verification"/></h2><p role="status"><T text="Checking phone verification…"/></p><span className="mobile-phone-action-placeholder" aria-hidden="true"/></section>;
    if (availability === "loading" || (controlled && authoritativeSession === null)) return <BrandLoading compact label="Checking phone verification…" />;
    if (availability !== "ready" || !session.authenticated && (!widgetId || !widgetToken)) return mode === "checkout" && guestAllowed ? null : <section
        className={mode === "mobileCheckout" ? "mobile-checkout-section mobile-phone-entry" : "mt-6 rounded-3xl border border-[#e8d7c9] bg-white p-5 shadow-sm sm:p-6"}
        aria-label={translate("Phone verification")}>
        <h2 className="text-xl font-semibold text-[#241715]"><T text="Phone verification is unavailable" /></h2>
        <p className="mt-2 text-sm leading-6 text-[#756763]">
            {!guestAllowed ? translate("Sign-in is needed to place an order. Your cart is saved. Please try verification again shortly.") : availability === "error"
                ? "We could not check verification right now. Please try again later. You can still place a pickup order as a guest."
                : "SMS sign-in is not enabled for this storefront yet. You can still place a pickup order as a guest."}
        </p>
        <button type="button" className="mt-3 min-h-11 underline" onClick={() => setRevision(value => value + 1)}><T text="Try again" /></button>{branchHelp}
    </section>;

    async function start() {
        if (busy || !widgetId || !widgetToken) return;
        const attempt = new AbortController();
        verification.current?.abort();verification.current=attempt;
        if(verificationTimer.current)clearTimeout(verificationTimer.current);
        const current=()=>alive.current&&verification.current===attempt&&!attempt.signal.aborted;
        const finish=()=>{if(verification.current!==attempt)return;if(verificationTimer.current)clearTimeout(verificationTimer.current);verificationTimer.current=null;if(current())setBusy(false);attempt.abort();};
        verificationTimer.current=setTimeout(()=>{
            if(!current())return;
            attempt.abort();exchanging.current=false;setBusy(false);
            setError("Verification took too long. Close the verification window and try again. Your cart is saved.");
        },120000);
        const signal=AbortSignal.any([attempt.signal,AbortSignal.timeout(15000)]);
        const waitForForeground = () => new Promise<void>(resolve => {
            if (document.visibilityState === "visible" || attempt.signal.aborted) {resolve();return;}
            function finishWaiting() {
                document.removeEventListener("visibilitychange", onVisibility);
                attempt.signal.removeEventListener("abort", finishWaiting);
                resolve();
            }
            function onVisibility() {if (document.visibilityState === "visible") finishWaiting();}
            document.addEventListener("visibilitychange", onVisibility);
            attempt.signal.addEventListener("abort", finishWaiting, {once:true});
        });
        onVerificationBusyChange?.(true);
        setBusy(true);
        setError(null);
        try {
            // A previous exchange may have completed after a lost response. Reuse that session.
            const recovered=await apiClient<CustomerSession>("/api/customer/identity/me",{credentials:"include",signal});
            if(!current())return;
            if(recovered.authenticated&&recovered.phone){await waitForForeground();if(!current())return;setSession(recovered);setNameDraft(recovered.name??"");if(onVerified)onVerified(recovered);else {onSessionChange?.(recovered);notifyCustomerIdentityChanged();}finish();return;}
            await apiClient<void>("/api/customer/identity/start", {
                method: "POST", credentials: "include",signal
            });
            const sdk = await loadWidget();
            if(!current())return;
            sdk.initSendOTP?.({
                widgetId,
                tokenAuth: widgetToken,
                success: result => {
                    if (!current() || exchanging.current) return;
                    const accessToken = proofFromWidget(result);
                    if (!accessToken) {
                        if (current()) {setError("Verification could not be completed. Please try again."); finish();}
                        return;
                    }
                    exchanging.current = true;
                    void (async () => {
                        try {
                            await apiClient<CustomerSession>("/api/customer/identity/exchange", {
                                method: "POST", credentials: "include", signal:AbortSignal.any([attempt.signal,AbortSignal.timeout(15000)]), body: JSON.stringify({accessToken})
                            });
                            await waitForForeground();
                            if (!current()) return;
                            const signedIn = await apiClient<CustomerSession>(
                                "/api/customer/identity/me", {credentials: "include",signal:AbortSignal.any([attempt.signal,AbortSignal.timeout(15000)])});
                            if (!signedIn.authenticated || !signedIn.phone) {
                                throw new Error("Customer session was not established");
                            }
                            await waitForForeground();
                            if (current()) {
                                setSession(signedIn);
                                setNameDraft(signedIn.name ?? "");
                                if (onVerified) onVerified(signedIn);
                                else {onSessionChange?.(signedIn);notifyCustomerIdentityChanged();}
                            }
                        } catch (failure) {
                            if (current()) setError(failure instanceof ApiError && failure.status === 429
                                ? "Too many sign-in attempts. Please wait up to an hour before trying a new OTP."
                                : "The OTP was accepted, but sign-in could not be completed. Please try again.");
                        } finally {
                            if(verification.current===attempt){exchanging.current = false;finish();}
                        }
                    })();
                },
                failure: () => {if (current() && !exchanging.current) {setError("Verification was cancelled or failed."); finish();}}
            });
        } catch (failure) {
            if(!current())return;
            setError(failure instanceof ApiError && failure.status === 429
                ? "Too many verification attempts. Please wait up to an hour before trying again."
                : guestAllowed ? "Verification is unavailable right now. You can continue as a guest." : translate("Verification is unavailable right now. Your cart is saved; try again."));
            finish();
        }
    }

    async function logout() {
        setBusy(true);
        setError(null);
        try {
            await logoutCustomerWithAlerts();
            if (alive.current) {
                setSession({authenticated: false});
                onSessionChange?.({authenticated: false});
                notifyCustomerIdentityChanged();
            }
            return true;
        } catch {
            if (alive.current) setError("Could not sign out. Please try again.");
            return false;
        } finally {
            if (alive.current) setBusy(false);
        }
    }

    async function saveName() {
        const name = nameDraft.trim();
        if (!name || name.length < 2 || name.length > 80) {
            setNameError("Enter your name (2 to 80 characters).");
            return;
        }
        setBusy(true);
        setNameError(null);
        try {
            await apiClient<void>("/api/customer/identity/me/name", {
                method: "PUT", credentials: "include", body: JSON.stringify({name})
            });
            const updated = await apiClient<CustomerSession>("/api/customer/identity/me", {credentials: "include"});
            if (!updated.authenticated) throw new Error("Session expired");
            if (alive.current) {setSession(updated); onSessionChange?.(updated); notifyCustomerIdentityChanged();}
        } catch {
            if (alive.current) setNameError("Could not save your name. Please check it and try again.");
        } finally {
            if (alive.current) setBusy(false);
        }
    }

    if (mode === "occasion" && session.authenticated) return <div className="flex flex-wrap items-center justify-between gap-3" aria-label="Verified occasion contact"><div><p className="font-semibold text-[#245b38]"><T text="✓ Phone verified" /></p><p className="mt-1 text-sm">{session.name || "Your Gokul account"} · {session.phone}</p></div><Link href="/profile" className="text-sm underline"><T text="Manage account" /></Link></div>;

    if (mode === "checkout" && !guestAllowed && !session.authenticated) return <section className="checkout-required-signin rounded-2xl border border-[#d9e5df] bg-white p-5" aria-label={translate("Sign in to checkout")}>
        <h2 className="text-xl font-bold"><T text="Verify your phone to continue" /></h2>
        <p className="mt-2 text-sm leading-6"><T text="Your cart stays saved. Sign in once to fill your contact details and keep your orders together." /></p>
        <button type="button" disabled={busy} onClick={() => {void start();}} className="mt-4 min-h-12 w-full rounded-xl bg-[#143936] px-5 font-bold text-white disabled:opacity-50">{busy ? translate("Please wait…") : translate("Verify with SMS")}</button>
        {error && <p role="alert" className="mt-3 text-sm text-[#9e2732]">{translate(error)}{branchHelp}</p>}
    </section>;

    if (mode === "mobileCheckout") return <section className="mobile-checkout-section mobile-phone-entry" data-verified={session.authenticated} aria-label={translate("Phone verification")}>
        <h2><T text={session.authenticated ? "Phone verified" : "Verify your phone"} /></h2>
        <p>{session.authenticated ? session.phone : translate("Verify your phone to place orders and receive order updates.")}</p>
        {!session.authenticated && <p role="status"><T text={busy ? "Verifying your phone…" : "Use the button below to verify your phone and continue."}/></p>}
        {error && <p role="alert">{translate(error)}{branchHelp}</p>}
    </section>;

    if (mode === "checkout" && compactVerified && session.authenticated) return <Link href="/profile" className="inline-flex min-h-11 items-center text-sm font-semibold text-[#7a1625] underline"><T text="Account" /></Link>;

    if (mode === "checkout") return <>
        {session.authenticated ? <div className="mb-5 flex flex-wrap items-center justify-between gap-3 rounded-2xl bg-[#f4faf4] p-4" aria-label="Verified pickup contact">
            <div><p className="text-sm font-semibold text-[#245b38]"><T text="Signed in · phone verified"/></p>
                <p className="mt-1 text-xs text-[#465a4a]"><T text="Your account details are filled in below."/></p></div>
            <Link href="/profile" className="text-sm font-semibold text-[#7a1625] underline"><T text="Account" /></Link>
        </div> : <div className="mb-5 rounded-2xl border border-[#eadfd6] p-4">
            <p className="text-sm font-semibold text-[#241715]"><T text="Checking out as a guest?"/></p>
            <p className="mt-1 text-xs text-[#756763]"><T text="Sign in to fill your verified number automatically."/></p>
            <button type="button" onClick={() => setPromptDismissed(false)} className="mt-2 text-sm font-semibold text-[#7a1625] underline"><T text="Sign in with SMS"/></button>
        </div>}
        {!session.authenticated && !promptDismissed && <div className="fixed inset-0 z-50 flex items-center justify-center bg-black/55 p-4" onMouseDown={event => {if (event.target === event.currentTarget) setPromptDismissed(true);}}>
            <div role="dialog" aria-modal="true" aria-labelledby="checkout-signin-title" className="w-full max-w-md rounded-3xl bg-white p-6 shadow-xl">
                <h2 id="checkout-signin-title" className="text-2xl font-bold text-[#241715]"><T text="Sign in for a faster checkout"/></h2>
                <p className="mt-2 text-sm leading-6 text-[#756763]"><T text="Verify your number to fill your pickup details. You can also continue as a guest."/></p>
                <button ref={promptButton} type="button" disabled={busy} onClick={() => {void start();}}
                    className="mt-6 min-h-12 w-full rounded-xl bg-[#7a1625] px-5 font-semibold text-white disabled:opacity-50"><T text={busy ? "Please wait…" : "Verify with SMS"}/></button>
                <button type="button" onClick={() => setPromptDismissed(true)} className="mt-3 min-h-11 w-full rounded-xl border border-[#eadfd6] font-semibold text-[#241715]"><T text="Continue as guest" /></button>
                {error && <p role="alert" className="mt-3 text-sm text-[#9e2732]">{translate(error)}{branchHelp}</p>}
            </div>
        </div>}
    </>;

    return <><section className="mt-6 rounded-3xl border border-[#e8d7c9] bg-white p-5 shadow-sm sm:p-6" aria-label={translate("Phone verification")}>
        <p className="text-xs font-bold uppercase tracking-[0.15em] text-[#a56e2e]"><T text="Your account" /></p>
        <h2 className="mt-2 text-xl font-semibold text-[#241715]"><T text={session.authenticated ? "Account details" : "Verify your phone"}/></h2>
        <p className="mt-2 text-sm leading-6 text-[#756763]">
            {session.authenticated ? "Update the name shown on your account or manage your sign-in."
                : guestAllowed ? translate("Optional verification helps secure your account. You can still place a pickup order as a guest.") : translate("Verify your phone to place orders and receive order updates.")}
        </p>
        {session.authenticated && session.phone && <p className="mt-2 text-sm font-semibold text-[#241715]"> <T text="Verified phone:"/> <span className="select-text">{session.phone}</span>
        </p>}
        {session.authenticated && <div className="mt-4">
            <label htmlFor="customer-display-name" className="block text-sm font-semibold text-[#241715]"><T text="Your name" /></label>
            <div className="mt-2 flex flex-wrap items-center gap-2">
                <input id="customer-display-name" type="text" autoComplete="name" maxLength={80} value={nameDraft}
                    onChange={event => setNameDraft(event.target.value)}
                    className="min-h-11 min-w-0 flex-1 rounded-xl border border-[#d8c6ba] bg-white px-3 text-base text-[#241715]"
                    placeholder={translate("Enter your name")} />
                <button type="button" disabled={busy || nameDraft.trim() === (session.name ?? "")}
                    onClick={() => {void saveName();}}
                    className="min-h-11 rounded-full border border-[#d8c6ba] px-4 text-sm font-semibold disabled:opacity-50"><T text="Save name" /></button>
            </div>
            {nameError && <p role="alert" className="mt-2 text-sm text-[#9e2732]">{nameError}</p>}
        </div>}
        <button type="button" disabled={busy} onClick={() => {if (session.authenticated) setLogoutOpen(true); else void start();}}
            className="mt-4 min-h-11 rounded-full bg-[#7a1625] px-6 py-2 text-sm font-semibold text-white disabled:opacity-50">
            <T text={busy ? "Please wait…" : session.authenticated ? "Sign out" : "Verify with SMS"}/>
        </button>
        {error && <p role="alert" className="mt-3 text-sm text-[#9e2732]">{translate(error)}{branchHelp}</p>}
    </section><LogoutConfirmation open={logoutOpen} onClose={() => setLogoutOpen(false)} onConfirm={logout} />{session.authenticated && <Link href="/profile/privacy" className="mt-4 flex min-h-12 items-center justify-between rounded-2xl border border-[#e8d7c9] bg-white px-5 text-sm font-semibold text-[#7a1625]"><T text="Privacy and data choices"/> <span aria-hidden="true">→</span></Link>}</>;
}
