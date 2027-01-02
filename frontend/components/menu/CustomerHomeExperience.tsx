"use client";
import HomeQuickActions from "@/components/customer/HomeQuickActions";
import DietaryLabel from "./DietaryLabel";
import CustomerIcon from "@/components/customer/CustomerIcon";
import LinkFeedback from "@/components/common/LinkFeedback";

import {T,useTranslation} from "@/lib/language";

import StorefrontWelcome from "@/components/common/StorefrontWelcome";
import Image from "next/image";
import Link from "next/link";
import {useEffect, useState, useSyncExternalStore, type FormEvent, type ReactNode} from "react";
import {useRouter} from "next/navigation";
import AppShell from "@/components/layout/AppShell";
import BranchSelector from "@/components/branch/BranchSelector";
import BranchRatingSummary from "@/components/branch/BranchRatingSummary";
import {getDeliveryLocationDraft, hasDeliveryModePreference, subscribeDeliveryLocationDraft} from "@/lib/deliveryLocationDraft";
import {modernDeliveryEnabled} from "@/lib/storefrontFulfilment";
import StorefrontFulfilment from "./StorefrontFulfilment";
import FloatingCartButton from "@/components/menu/FloatingCartButton";
import CampaignMedia from "@/components/menu/CampaignMedia";
import {useStorefrontConfiguration, type StorefrontFeatures} from "@/hooks/useStorefrontFeatures";
import {useSelectedBranch} from "@/hooks/useSelectedBranch";
import {useCart} from "@/hooks/useCart";
import {getMenu} from "@/services/menuApi";
import {apiClient} from "@/services/apiClient";
import {visibleCampaigns} from "@/lib/campaigns";
import {usesDirectOrderingHome} from "@/lib/entryIntent";
import type {MenuCategory} from "@/types/menu";
import type {HomepageCampaign} from "@/types/campaign";
import styles from "./CustomerHomeExperience.module.css";

interface Highlights {trendingProductIds: number[]; newProductIds: number[]}

const homeFoodPhotos = {
    sweets: "/menu-sweets-banner.webp",
    snacks: "/menu-snacks-banner.webp",
    feast: "/arrival-mithai.webp"
};

function categoryFallback(name: string) {
    if (/sweet|mithai|मिठाई|dessert/i.test(name)) return homeFoodPhotos.sweets;
    if (/namkeen|snack|biscuit|नमकीन/i.test(name)) return homeFoodPhotos.snacks;
    return null;
}

const orderingCategories = [
    {label: "Sweets", names: [/\bsweets?\b/i, /मिठाई/]},
    {label: "Restaurant", names: [/\brestaurant\b/i, /\bthali\b/i, /\bmeals?\b/i, /थाली/, /\b(?:pizza|noodles|burgers?)\b/i]},
    {label: "Namkeen", names: [/\bnamkeen\b/i, /नमकीन/]},
    {label: "Biscuits", names: [/\bbiscuits?\b/i, /बिस्कुट/]},
    {label: "Chocolates", names: [/\bchocolates?\b/i, /चॉकलेट/]}
];

/** Use the selected branch's actual categories and preserve its configured order for the rest. */
function homeCategoryEntries(categories: MenuCategory[], directOrdering: boolean) {
    if (!directOrdering) return categories.map(category => ({category, label: null}));
    const pinnedIds = new Set<number>();
    const pinned = orderingCategories.flatMap(({label, names}) => {
        const available = categories.filter(item => !pinnedIds.has(item.id));
        const exact = available.find(item => item.name.trim().toLowerCase() === label.toLowerCase());
        const category = exact ?? names.map(pattern => available.find(item => pattern.test(item.name))).find(Boolean);
        if (!category) return [];
        pinnedIds.add(category.id);
        return [{category, label: exact ? label : null}];
    });
    return [...pinned, ...categories.filter(category => !pinnedIds.has(category.id)).map(category => ({category, label: null}))];
}


export default function CustomerHomeExperience({fallback}: {fallback: ReactNode}) {
    useTranslation();
    const {features} = useStorefrontConfiguration();
    if (!features) return <AppShell showSocialPopup={false}><StorefrontWelcome /></AppShell>;
    return features.customerHomeV2 ? <Storefront features={features} /> : fallback;
}

function Storefront({features}: {features: StorefrontFeatures}) {
    const translate = useTranslation();
    const deliveryLocation = useSyncExternalStore(subscribeDeliveryLocationDraft, getDeliveryLocationDraft, () => undefined);
    const deliveryPreferred = useSyncExternalStore(subscribeDeliveryLocationDraft, hasDeliveryModePreference, () => false);
    const locationFirst = features.deliveryLocalityCheck && features.deliveryAddressBoundaries && features.deliveryCheckout;
    const directOrdering = usesDirectOrderingHome(features);
    const compactHome = directOrdering && (features.futuristicStorefrontV2 || features.checkoutExperienceV2);
    const router = useRouter();
    const [moreCategories, setMoreCategories] = useState(false);
    const {branch} = useSelectedBranch();
    const campaignBranchId = branch?.id;
    const cart = useCart();
    const [menu, setMenu] = useState<{branchId: number; categories: MenuCategory[]} | null>(null);
    const [highlights, setHighlights] = useState<{branchId: number; data: Highlights} | null>(null);
    const [campaigns, setCampaigns] = useState<HomepageCampaign[]>([]);
    const [failedMedia, setFailedMedia] = useState<string[]>([]);
    const [failedPhotos, setFailedPhotos] = useState<string[]>([]);
    const [now, setNow] = useState(0);
    const [error, setError] = useState<{branchId: number; message: string} | null>(null);
    const [reload, setReload] = useState(0);
    const categories = menu?.branchId === branch?.id ? menu?.categories ?? [] : [];
    const products = categories.flatMap(category => category.products).filter(product => product.available);
    const ranked = highlights?.branchId === branch?.id ? highlights?.data : null;
    const candidates = features.homepageCampaigns ? visibleCampaigns(campaigns, now,
        features.controlledCampaignPublishing ? branch?.id ?? -1 : undefined)
        .filter(campaign => !failedMedia.includes(`${campaign.id}:${campaign.updatedAt}`)) : [];
    const hero = candidates.find(campaign => campaign.type === "HERO");
    const special = candidates.find(campaign => campaign.type === "FEATURE");
    const photographed = products.filter(product => product.imageUrl && !failedPhotos.includes(product.imageUrl));
    const heroProduct = photographed[0];
    const featuredIds = [...new Set([...(ranked?.trendingProductIds ?? []), ...(ranked?.newProductIds ?? []),
        ...(compactHome ? photographed.map(product => product.id) : [])])]
        .filter(id => products.some(product => product.id === id)).slice(0, 3);
    const categoryEntries = homeCategoryEntries(categories, directOrdering);
    const visibleCategories = compactHome && !moreCategories ? categoryEntries.slice(0, 8) : categoryEntries;
    const menuError = error?.branchId === branch?.id ? error?.message : null;

    useEffect(() => {
        if (!branch) return;
        const controller = new AbortController();
        getMenu(branch.id, controller.signal).then(categories => {
            if (!controller.signal.aborted) {setMenu({branchId: branch.id, categories}); setError(null);}
        }).catch(error => {if (!controller.signal.aborted) setError({branchId: branch.id, message: error.message});});
        // Optional merchandising never controls whether the live menu loads.
        apiClient<Highlights>(`/api/branches/${branch.id}/storefront-highlights`, {
            signal: AbortSignal.any([controller.signal, AbortSignal.timeout(10_000)])
        }).then(data => {if (!controller.signal.aborted) setHighlights({branchId: branch.id, data});})
            .catch(error => {if (!controller.signal.aborted) console.warn("Optional menu highlights unavailable.", error);});
        return () => controller.abort();
    }, [branch, reload]);

    useEffect(() => {
        if (!features.homepageCampaigns) return;
        const controller = new AbortController();
        async function load() {
            try {
                const data = await apiClient<HomepageCampaign[]>(`/api/storefront/campaigns${features.controlledCampaignPublishing && campaignBranchId ? `?branchId=${campaignBranchId}` : ""}`, {
                    signal: AbortSignal.any([controller.signal, AbortSignal.timeout(5000)])
                });
                if (!controller.signal.aborted) {setCampaigns(data); setNow(Date.now());}
            } catch (error) {
                if (!controller.signal.aborted) {
                    console.warn("Optional campaigns unavailable; showing default storefront.", error);
                    setCampaigns([]);
                }
            }
        }
        void load();
        const fetchTimer = window.setInterval(load, 30_000);
        const clockTimer = window.setInterval(() => setNow(Date.now()), 1000);
        return () => {controller.abort(); window.clearInterval(fetchTimer); window.clearInterval(clockTimer);};
    }, [features.homepageCampaigns, features.controlledCampaignPublishing, campaignBranchId]);


    function mediaFailure(campaign: HomepageCampaign) {
        console.warn("Campaign media unavailable; selecting the next campaign.", campaign.id);
        setFailedMedia(current => [...current, `${campaign.id}:${campaign.updatedAt}`]);
    }

    function searchMenu(event: FormEvent<HTMLFormElement>) {
        event.preventDefault();
        const query = String(new FormData(event.currentTarget).get("q") ?? "").trim().slice(0, 100);
        router.push(query ? `/menu?${new URLSearchParams({q: query})}` : "/menu");
    }

    const categorySection = (
        <section className={styles.categorySection}>
            <div className={styles.sectionHeading}><div>{!compactHome && <p className={styles.eyebrow}><T text="Something for every mood" /></p>}<h2><T text="What are you craving?" /></h2></div><Link href="/menu"><T text="View menu" /><LinkFeedback /></Link></div>
            {!branch && <p><T text="Choose a branch to see its menu and prices." /></p>}
            {branch && menu?.branchId !== branch.id && !menuError && (compactHome
                ? <div className={styles.categoryLoading} role="status"><span className="sr-only"><T text="Loading your branch menu..." /></span><span/><span/><span/><span/></div>
                : <p role="status"><T text="Loading your branch menu..." /></p>)}
            {menuError && <div role="alert"><p>{menuError}</p><button onClick={() => setReload(value => value + 1)} className="min-h-11 underline"><T text="Try again" /></button> · <Link href="/menu" className="underline"><T text="Open menu" /><LinkFeedback /></Link></div>}
            <div className={styles.categories}>{visibleCategories.map(({category, label}, index) => {
                const photo = photographed.find(product => product.categoryId === category.id);
                const imageUrl = photo?.imageUrl ?? (compactHome ? categoryFallback(category.name) : null);
                return <Link key={category.id} href={`/menu?category=${category.id}`} className={styles.category}>
                    <div className={styles.categoryPhoto}>{imageUrl
                        ? <Image src={imageUrl} alt="" fill sizes={compactHome ? "(max-width: 640px) 24vw, 140px" : "(max-width: 640px) 40vw, 200px"}
                            className={photo ? "object-cover" : styles.categoryFallback}
                            onError={photo ? () => setFailedPhotos(current => [...current, imageUrl]) : undefined} />
                        : <span aria-hidden="true">{compactHome ? <CustomerIcon kind="menu"/> : directOrdering
                            ? category.name.trim().charAt(0) : String(index + 1).padStart(2, "0")}</span>}</div>
                    <span>{label ? <T text={label} /> : category.name}</span>
                <LinkFeedback /></Link>;
            })}</div>
            {compactHome && categoryEntries.length > 8 && <button type="button" className={styles.moreCategories}
                aria-expanded={moreCategories} onClick={() => setMoreCategories(value => !value)}>
                <T text={moreCategories ? "Show fewer categories" : "Show more categories"} />
            </button>}
            {menu && menu.branchId === branch?.id && !products.length && <p><T text="No items are currently available at this branch." /></p>}
        </section>
    );

    return <AppShell editorial showSocialPopup={false}>
        <div className={`gokul-editorial-home ${styles.home} ${features.futuristicStorefrontV2 || features.checkoutExperienceV2 ? styles.future : ""} ${directOrdering ? styles.orderingHome : ""} ${compactHome ? styles.shopHome : ""}`}>
        <div className={compactHome ? styles.orderingTop : undefined}>
        {locationFirst && compactHome && <StorefrontFulfilment home/>}
        {locationFirst && !compactHome && <Link href="/delivery/check?location=1&from=home" className={styles.deliveryEntry}>
            {compactHome && <span className={styles.deliveryIcon} aria-hidden="true"><CustomerIcon kind="pin"/></span>}
            <span className={styles.deliveryCopy}><strong>{deliveryLocation ? <><T text="Deliver to"/> {deliveryLocation.locality}</> : <T text="Where should we deliver?"/>}</strong>
                <span><T text={deliveryLocation ? "Change delivery address" : "Use a saved address or choose on the map"}/></span></span>
            <span aria-hidden="true">›</span><LinkFeedback />
        </Link>}
        {compactHome && branch ? <section className={styles.shopIdentity} aria-label={translate("Ordering branch")}>
            <div className={styles.shopBranchName}>
                <small><T text={locationFirst && !(deliveryLocation || deliveryPreferred) ? "Collect from" : "Menu from"}/></small>
                <strong>{branch.name}</strong>
            </div>
            <div className={styles.shopBranchActions}>
                {features.branchExperience && <BranchRatingSummary key={branch.id} branchId={branch.id} branchName={branch.name}/>}
                <BranchSelector compact destination="stay"/>
            </div>
        </section> : <div className={styles.location}><span className={styles.eyebrow}><T text="Good taste starts here" /></span><BranchSelector destination={directOrdering ? "stay" : "menu"} /></div>}
        {compactHome && <form role="search" className={styles.menuSearch} onSubmit={searchMenu}>
            <label className="sr-only" htmlFor="home-menu-search"><T text="Search the menu"/></label>
            <button type="submit" aria-label={translate("Search")} className={styles.searchSubmit}><span className={styles.searchGlyph} aria-hidden="true"/></button>
            <input id="home-menu-search" type="search" name="q" maxLength={100} autoComplete="off"
                   placeholder={translate("Search the menu")} enterKeyHint="search" />
        </form>}
        {compactHome && !(locationFirst && modernDeliveryEnabled(features) && (deliveryLocation || deliveryPreferred)) && <div className="flex flex-wrap gap-x-5 text-sm font-semibold text-[#771e39]">
            {features.deliveryLocalityCheck && !locationFirst && <Link href="/delivery/check" className="inline-flex min-h-11 items-center underline">
                <T text="Explore delivery by area"/><LinkFeedback/>
            </Link>}
            <Link href={cart.isEmpty ? "/menu" : locationFirst && deliveryLocation ? "/delivery/check?schedule=1" : locationFirst && modernDeliveryEnabled(features) && deliveryPreferred ? "/delivery/check?location=1&from=home" : "/checkout/pickup"} className="inline-flex min-h-11 items-center underline">
                <T text="Order for later"/><LinkFeedback/>
            </Link>
        </div>}
        </div>
        {directOrdering && !compactHome && categorySection}
        {compactHome ? <section className={styles.shopHero}>
            <Image src={homeFoodPhotos.feast} alt="" fill sizes="(max-width: 640px) 100vw, 900px" className={styles.shopHeroImage}/>
            <div className={styles.shopHeroCopy}>
                <h1><T text="Sweets for every occasion"/></h1>
                <Link href="/menu" className={styles.shopOrder}><T text="Order Now" /> <span aria-hidden="true">→</span><LinkFeedback /></Link>
            </div>
        </section> : <section className={styles.hero}>
            <div className={styles.heroCopy}>
                <p className={styles.eyebrow}>Gokul Sweets &nbsp; / &nbsp; Made for your cravings</p>
                <h1>{hero?.title ?? <><T text="Sweet moments." /><br /><em><T text="Savour every bite." /></em></>}</h1>
                <p className={styles.intro}>{hero?.subtitle ?? "From something sweet to a savoury treat. Find your favourites, choose a pickup time, and make a little room for joy."}</p>
                <div className={styles.actions}>
                    <Link href="/menu" className={styles.primary}><T text="Order Now" /><LinkFeedback /></Link>
                    {(!directOrdering || (hero?.ctaTarget && hero.ctaTarget !== "/menu")) && <Link href={hero?.ctaTarget ?? "/menu"} className={styles.secondary}>{hero?.ctaLabel ?? translate("Explore Menu")}<LinkFeedback /></Link>}
                </div>
                <p className={styles.pickupNote}><span aria-hidden="true" /> {features.contextualStorefrontV2
                    ? `Browsing ${branch?.name ?? "your chosen branch"} · Branch prices and pickup choices confirmed before payment`
                    : `Pickup at ${branch?.name ?? "your chosen branch"} · Order now or plan ahead`}</p>
                {features.deliveryLocalityCheck && !locationFirst && <Link href="/delivery/check" className={styles.secondary}><T text="Explore delivery by area" /><LinkFeedback /></Link>}
            </div>
            {hero ? <div className={styles.heroMedia}><CampaignMedia key={`${hero.id}:${hero.updatedAt}`} campaign={hero} hero accessible={features.accessibleOrderingV2} onUnavailable={() => mediaFailure(hero)} /></div>
                : heroProduct?.imageUrl ? <div className={styles.heroMedia}>
                    <div className={styles.foodPhoto}>
                        <Image src={heroProduct.imageUrl} alt={heroProduct.name} fill sizes="(max-width: 768px) 100vw, 50vw" loading="eager" className="object-cover"
                            onError={() => setFailedPhotos(current => [...current, heroProduct.imageUrl!])} />
                        <div className={styles.photoCaption}><span><T text="On the menu" /></span><strong>{heroProduct.name}</strong>
                            <Link href={`/menu?category=${heroProduct.categoryId}`}><T text="Take a look" /><LinkFeedback /></Link></div>
                    </div>
                    {photographed[1]?.imageUrl && <div className={styles.insetPhoto}>
                        <Image src={photographed[1].imageUrl} alt={photographed[1].name} fill sizes="150px" className="object-cover"
                            onError={() => setFailedPhotos(current => [...current, photographed[1].imageUrl!])} />
                    </div>}
                </div> : <div className={styles.wordmark} aria-hidden="true"><span>A little</span><strong>sweet.<br />A little<br /><em>savoury.</em></strong><span>A whole lot of Gokul.</span></div>}
        </section>}
        {compactHome && categorySection}
        {compactHome && hero && <section className={styles.shopCampaign}>
            <CampaignMedia key={`${hero.id}:${hero.updatedAt}`} campaign={hero} hero accessible={features.accessibleOrderingV2}
                onUnavailable={() => mediaFailure(hero)} />
            <div><h2>{hero.title}</h2>{hero.subtitle && <p>{hero.subtitle}</p>}
                {hero.ctaTarget && <Link href={hero.ctaTarget}>{hero.ctaLabel ?? translate("Explore Menu")}<LinkFeedback /></Link>}
            </div>
        </section>}
        <HomeQuickActions hideBranchSummary={compactHome}/>
        {!directOrdering && <nav aria-label="Ordering steps" className={styles.steps}>
            <span><b>01</b> <T text="Find your favourites" /></span><span><b>02</b> <T text="Pick your time" /></span><span><b>03</b> <T text="Collect & enjoy" /></span>
        </nav>}
        {!directOrdering && categorySection}
        {featuredIds.length > 0 && !(locationFirst && modernDeliveryEnabled(features) && (deliveryLocation || deliveryPreferred)) && <section className={styles.categorySection}>
            <div className={styles.sectionHeading}><div>{!compactHome && <p className={styles.eyebrow}>A little inspiration</p>}<h2><T text={compactHome ? "From our menu" : "Worth a taste"}/></h2></div></div>
            <div className={styles.highlights}>{featuredIds.flatMap(id => products.filter(product => product.id === id)).map(product =>
                <Link key={product.id} href={`/menu?category=${product.categoryId}`} className={styles.highlight}>
                    {product.imageUrl && !failedPhotos.includes(product.imageUrl) && <div className={styles.highlightImage}><Image src={product.imageUrl} alt={product.name} fill sizes="(max-width: 767px) 96px, 33vw" className="object-cover"
                        onError={() => setFailedPhotos(current => [...current, product.imageUrl!])} /></div>}
                    <div className={compactHome ? styles.shopProductCopy : "p-5"}>{!compactHome && <p className={styles.eyebrow}>{ranked?.trendingProductIds.includes(product.id) ? "Branch favourite" : "New to the menu"}</p>}
                        <DietaryLabel vegetarian={product.vegetarian}/><h3 className="mt-2 text-xl font-bold">{product.name}</h3>{compactHome && <div className={styles.shopProductPrice}><strong>{new Intl.NumberFormat("en-IN",{style:"currency",currency:"INR",maximumFractionDigits:2,minimumFractionDigits:0}).format(product.price)} <small><T text={product.saleMode==="WEIGHT"?"/kg":"per item"}/></small></strong><span><T text="View"/> ›</span></div>}<span className="mt-3 inline-block text-sm"><T text="Discover on the menu" /></span></div>
                <LinkFeedback /></Link>)}</div>
        </section>}
        {!compactHome && <section className={styles.later}>
            <div><p className={styles.eyebrow}>Good things are worth planning</p><h2>Your next sweet occasion,<br /><em>sorted.</em></h2><p><T text="Choose your favourites. We'll show pickup dates that fit your whole cart." /></p></div>
            <Link href={cart.isEmpty ? "/menu" : locationFirst && deliveryLocation ? "/delivery/check?schedule=1" : locationFirst && modernDeliveryEnabled(features) && deliveryPreferred ? "/delivery/check?location=1&from=home" : "/checkout/pickup"} className={styles.primary}><T text="Order for later" /><LinkFeedback /></Link>
        </section>}
        {special && <section className="mb-8 grid items-center gap-5 rounded-3xl border border-[#eadfd6] bg-white p-5 md:grid-cols-2">
            <CampaignMedia key={`${special.id}:${special.updatedAt}`} campaign={special} accessible={features.accessibleOrderingV2} onUnavailable={() => mediaFailure(special)} />
            <div><p className="text-xs font-bold uppercase text-[#c88a20]"><T text="Gokul specials" /></p><h2 className="mt-2 text-2xl font-bold">{special.title}</h2>
                {special.subtitle && <p className="mt-2 text-sm text-[#756763]">{special.subtitle}</p>}
                {special.ctaTarget && <Link href={special.ctaTarget} className="mt-4 inline-flex min-h-12 items-center rounded-xl bg-[#7a1625] px-5 font-bold text-white!">{special.ctaLabel}<LinkFeedback /></Link>}
            </div>
        </section>}
        </div>
        <div className={cart.itemCount ? "h-20" : ""} />
        <FloatingCartButton />
    </AppShell>;
}
