"use client";
import {T,LanguagePicker,useTranslation} from "@/lib/language";
import LinkFeedback from "@/components/common/LinkFeedback";


import Image from "next/image";
import Link from "next/link";
import {usePathname} from "next/navigation";
import {useEffect, useState, type MouseEvent} from "react";
import HomeQuickActions from "@/components/customer/HomeQuickActions";
import BranchSelector from "@/components/branch/BranchSelector";
import CampaignMedia from "@/components/menu/CampaignMedia";
import {useSelectedBranch} from "@/hooks/useSelectedBranch";
import {usePhoneViewport} from "@/hooks/usePhoneViewport";
import {getActiveBranches} from "@/services/branchApi";
import {apiClient} from "@/services/apiClient";
import {visibleCampaigns} from "@/lib/campaigns";
import type {Branch} from "@/types/branch";
import type {HomepageCampaign} from "@/types/campaign";
import styles from "./EditorialArrival.module.css";

export default function EditorialArrival({campaignsEnabled, accessible, branchExperience = false, occasionEnquiries = false, directOrdering = false}: {
    campaignsEnabled: boolean; accessible: boolean; branchExperience?: boolean; occasionEnquiries?: boolean; directOrdering?: boolean;
}) {
    const translate = useTranslation();
    const pathname = usePathname();
    const phone=usePhoneViewport();

    const {branch} = useSelectedBranch();
    const [branches, setBranches] = useState<Branch[]>([]);
    const [branchState, setBranchState] = useState<"loading" | "ready" | "error">("loading");
    const [branchRetry, setBranchRetry] = useState(0);
    const [campaigns, setCampaigns] = useState<HomepageCampaign[]>([]);
    const [branchPhotos, setBranchPhotos] = useState<Record<number, string>>({});
    const [failed, setFailed] = useState<number[]>([]);
    const [failedBranchPhotos, setFailedBranchPhotos] = useState<number[]>([]);
    const [now, setNow] = useState(0);

    useEffect(() => {
        const controller = new AbortController();
        void Promise.resolve().then(() => { if (!controller.signal.aborted) setBranchState("loading"); });
        getActiveBranches(AbortSignal.any([controller.signal, AbortSignal.timeout(10000)])).then(list => {
            if (controller.signal.aborted) return;
            const active = list.filter(item => item.active !== false);
            setBranches(active);
            setBranchState("ready");
            if (!campaignsEnabled || branchExperience) return;
            // A branch-specific published poster can illustrate its own card; never imply an unconfigured capability.
            void Promise.all(active.map(async item => {
                try {
                    const data = await apiClient<HomepageCampaign[]>(`/api/storefront/campaigns?branchId=${item.id}`, {
                        signal: controller.signal
                    });
                    const matched = visibleCampaigns(data, Date.now(), item.id)
                        .find(value => value.branchId === item.id && value.type === "HERO");
                    const photo = matched?.fallbackMediaUrl
                        ?? (matched?.mediaType?.startsWith("image/") ? matched.mediaUrl : null);
                    return photo ? [item.id, photo] as const : null;
                } catch { return null; }
            })).then(rows => {
                if (!controller.signal.aborted) setBranchPhotos(Object.fromEntries(rows.filter(
                    (row): row is readonly [number, string] => row !== null
                )));
            });
        }).catch(error => {
            if (!controller.signal.aborted) { console.warn("Branch discovery unavailable.", error); setBranchState("error"); }
        });
        return () => controller.abort();
    }, [campaignsEnabled, branchExperience, branchRetry]);

    useEffect(() => {
        if (!campaignsEnabled) return;
        const controller = new AbortController();
        const load = async () => {
            try {
                const list = await apiClient<HomepageCampaign[]>("/api/storefront/campaigns", {
                    signal: controller.signal
                });
                if (!controller.signal.aborted) {setCampaigns(list); setNow(Date.now());}
            } catch (error) {
                if (!controller.signal.aborted) console.warn("Entrance campaign unavailable.", error);
            }
        };
        void load();
        const timer = window.setInterval(load, 30_000);
        return () => {controller.abort(); window.clearInterval(timer);};
    }, [campaignsEnabled]);

    const hero = visibleCampaigns(campaigns, now, branch?.id ?? -1)
        .find(value => value.type === "HERO" && !failed.includes(value.id));

    function orderFood(event: MouseEvent<HTMLAnchorElement>) {
        if (pathname !== "/branches" || event.defaultPrevented || event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return;
        const target = document.getElementById("gokul-branches");
        if (!target) return;
        event.preventDefault();
        target.scrollIntoView({behavior: window.matchMedia("(prefers-reduced-motion: reduce)").matches ? "instant" : "smooth"});
    }

    return <div className={`gokul-arrival ${styles.arrival}`}>
        <section className={styles.hero} aria-labelledby="gokul-arrival-title">
            {hero && <div className={styles.media}><CampaignMedia
                campaign={hero} hero immersive accessible={accessible}
                onUnavailable={() => setFailed(current => [...current, hero.id])}
            /></div>}
            <div className={styles.scrim} aria-hidden="true" />
            <div className={styles.topbar}>
                <Link href="/" className={styles.logo} aria-label="Gokul Sweets · Home">Gokul <span>SWEETS &amp; RESTAURANTS</span></Link>
                <nav aria-label="Welcome navigation">
                    <a href="#gokul-arrival-title" aria-current="page"><T text="Home" /></a>
                    <Link href="/about"><T text="Our story" /><LinkFeedback /></Link>
                    <a href="#gokul-branches"><T text="Our branches" /></a>
                    <Link href="/branches" onClick={orderFood} className={styles.orderFood}><T text="Order food" /><LinkFeedback /></Link>
                </nav>
                <LanguagePicker />
            </div>
            <div className={styles.heroCopy}>
                <p>GOKUL SWEETS &amp; RESTAURANTS</p>
                <h1 id="gokul-arrival-title"><T text="A little joy" /><br /><T text="in every visit." /></h1>
                <span><T text="Fresh sweets, snacks and meals for the moments you share. Order ahead and collect at your chosen branch." /></span>
                <div className={styles.actions}>
                    <Link href="/branches" onClick={orderFood} className={styles.orderFood}><T text="Order food" /><LinkFeedback /></Link>
                    <Link href={occasionEnquiries ? "/occasions/branches" : "/branches"}><T text="Plan an occasion" /><LinkFeedback /></Link>
                </div>
            </div>
            <a className={styles.scrollCue} href="#gokul-discovery" onClick={event => {
                const target = document.getElementById("gokul-discovery");
                if (!target) return;
                event.preventDefault();
                target.scrollIntoView({behavior: window.matchMedia("(prefers-reduced-motion: reduce)").matches ? "instant" : "smooth"});
                window.history.replaceState(window.history.state, "", "#gokul-discovery");
            }}>
                <span className={styles.scrollCueText}><T text="Scroll to explore" /></span>
                <span className={styles.scrollCueIcon} aria-hidden="true"><span /></span>
            </a>
        </section>
        <div id="gokul-discovery" className={styles.discovery}><HomeQuickActions/></div>
        <section id="gokul-branches" className={styles.branches}>
            <div className={styles.sectionHead}>
                <span><T text="OUR BRANCHES" /></span><h2><span className="arrival-desktop-copy"><T text="Your next visit starts here." /></span><span className="arrival-mobile-copy"><T text="Choose where you’ll collect"/></span></h2>
                <p><T text="Choose a Gokul branch near you to see its live menu and pickup choices." /></p>
            </div>
            <div className={styles.branchGrid}>
                {branches.map(item => <article className={`${styles.branchCard} ${directOrdering ? styles.directBranchCard : ""} arrival-pickup-card ${item.operational===false?"arrival-pickup-card--closed":""}`} key={item.id}>
                    {!failedBranchPhotos.includes(item.id) && branchExperience && item.coverImageUrl
                        ? <picture><source media="(max-width: 700px)" srcSet={item.mobileCoverImageUrl || item.coverImageUrl} />
                            <img src={item.coverImageUrl} alt={item.coverAltText || item.name} loading={phone===true?"lazy":undefined} decoding={phone===true?"async":undefined}
                                className={styles.branchPhoto} onError={() => setFailedBranchPhotos(current => [...current, item.id])} /></picture>
                        : !branchExperience && branchPhotos[item.id] && <Image src={branchPhotos[item.id]} alt={item.name}
                            fill sizes="(max-width: 700px) 100vw, 50vw" className={styles.branchPhoto} />}
                    <div className={`${styles.branchCopy} arrival-pickup-copy`}>
                        <span>{item.city ?? "GOKUL BRANCH"}</span><h3>{item.name}</h3>
                        <p>{branchExperience ? item.description || item.city || item.address || translate("Explore this branch") : item.city ?? item.address ?? "Explore this branch’s live menu and pickup choices."}</p>
                        {branchExperience && item.operational !== false && <p><T text={item.pickupAvailable ? "Order for pickup" : "Online pickup unavailable"} /></p>}
                        <p className="arrival-mobile-address">{[item.address,item.city,item.pincode].filter(Boolean).join(", ")||translate("Contact the branch for its pickup address")}</p>
                        {phone===true&&<span className="arrival-pickup-status"><T text={item.operational===false?"Currently not operational":item.pickupAvailable?"Collect your order here":"Online pickup unavailable"}/></span>}
                        {directOrdering ? <div className={styles.branchActions}>
                            <BranchSelector cardBranch={item} actionLabel="Browse menu" />
                            <Link href={`/branches/${item.id}`} aria-label={`${translate("Branch details")} · ${item.name}`}><T text="Branch details" /><LinkFeedback /></Link>
                        </div> : <span className={styles.cardPrompt}><T text={item.operational===false?"Currently not operational":"Explore this branch"} /></span>}
                    </div>
                    {!directOrdering && <BranchSelector cardBranch={item} destination={branchExperience ? "branchHome" : "menu"} />}
                </article>)}
            </div>
            {branchState === "loading" && <div className={styles.branchLoading} role="status"><div aria-hidden="true" className={styles.branchSkeleton}><span /><span /><span /></div><p>Loading branches…</p></div>}
            {branchState === "error" && <div className={styles.branchFallback} role="alert"><p>Could not load branches. Please try again.</p><button type="button" onClick={() => setBranchRetry(n => n + 1)}>Retry</button></div>}
            {branchState === "ready" && !branches.length && <p className={styles.branchFallback}><T text="Branch details will appear here when available. You can still explore the menu." /></p>}
        </section>
    </div>;
}
