"use client";
import {getCartSnapshot,parseCart,saveCart} from "@/lib/cartStorage";
import {prospectiveDeliveryCart} from "@/lib/deliveryCartChange";
import {getMatchingStoredBranchSnapshot,getStoredBranchSnapshot} from "@/lib/branchStorage";
import {standaloneCartItems} from "@/lib/cartMeals";
import MealShortcut from "@/components/meal/MealShortcut";
import {useBranchMeals} from "@/hooks/useBranchMeals";
import MealCollection from "@/components/meal/MealCollection";
import {mealCanBeBuilt,mealProductsForPickup} from "@/lib/mealAvailability";
import BrandLoading from "@/components/common/BrandLoading";
import {blockExpiredMenuService, datedMenuAvailable, menuServiceDeadline} from "@/lib/datedMenuAvailability";
import MenuToolbar,{measureMenuToolbar} from "./MenuToolbar";
import {reportLoadingStage} from "@/lib/customerLoading";
import dynamic from "next/dynamic";
import {getPickupSlotSnapshot} from "@/lib/checkoutStorage";
import {pickupIsFresh} from "@/lib/pickupFreshness";
import {menuFamily,retailCollections} from "@/lib/menuPresentation";
import RetailSweetRail from "./RetailSweetRail";
import MenuExperience from "./MenuExperience";
import SavedDishesHelp from "./SavedDishesHelp";
import {useMenuFavourites} from "@/hooks/useMenuFavourites";
import MenuCampaignBanners from "./MenuCampaignBanners";
import {useBranchMenuAppearance} from "@/hooks/useBranchMenuAppearance";
import MenuCategorySection from "./MenuCategorySection";
import MenuOffers from "./MenuOffers";
import {OPEN_ORDERING_TOUR} from "@/lib/orderingTour";
import FloatingMenuCategories from "./FloatingMenuCategories";
const MobileMenuPickup=dynamic(()=>import("./MobileMenuPickup"));
import MobileMenuSuggestions from "./MobileMenuSuggestions";
import {useMenuServiceRefresh} from "@/hooks/useMenuServiceRefresh";
import LinkFeedback from "@/components/common/LinkFeedback";

import {useStorefrontFeatures} from "@/hooks/useStorefrontFeatures";
import BranchSelector from "@/components/branch/BranchSelector";
import {usesDirectOrderingHome} from "@/lib/entryIntent";
import {usePhoneViewport} from "@/hooks/usePhoneViewport";
import {apiClient} from "@/services/apiClient";
import {MENU_READ_RETRY_DEADLINE_MS, retryMenuRead} from "@/services/availabilityApi";
import {matchesMobileFilters,mobileMenuRows,type PortionGroup} from "@/lib/mobileMenu";
import {progressiveBatches} from "@/lib/progressiveBatches";
import {readMenuBrowse,readMenuBrowseEntry,writeMenuBrowse,writeMenuBrowseEntry,browserMenuStorage,type MenuBrowseState} from "@/lib/menuBrowseState";
import {matchesMenuSearch,menuSearchRank,normalizeMenuSearch} from "@/lib/menuSearch";
import MobileMenuFilters from "./MobileMenuFilters";
import {T,useTranslation} from "@/lib/language";
import {groupMenuProducts} from "@/lib/menuGroups";

import Link from "next/link";
import {useSearchParams} from "next/navigation";
import BranchMenuGallery from "@/components/menu/BranchMenuGallery";
import BranchRatingSummary from "@/components/branch/BranchRatingSummary";
import BranchMenuAppearance from "@/components/menu/BranchMenuAppearance";
import NewBranchItems from "@/components/menu/NewBranchItems";
import {useDeliveryMenuPreview} from "@/hooks/useDeliveryMenuPreview";
import {useDateAvailability} from "@/components/menu/PickupContext";

import {
    type ReactNode,
    useCallback,
    useEffect,
    useLayoutEffect,
    useMemo,
    useRef,
    useState
} from "react";

import MenuSearch
    from "@/components/menu/MenuSearch";

import CategoryTabs
    from "@/components/menu/CategoryTabs";

import ProductGrid
    from "@/components/menu/ProductGrid";

import WeightSelectorSheet
    from "@/components/menu/WeightSelectorSheet";

import {
    ProductSkeletonGrid
} from "@/components/menu/ProductSkeleton";

import FloatingCartButton
    from "@/components/menu/FloatingCartButton";

import {
    getMenu
} from "@/services/menuApi";

import {
    getProductRatingSummaries
} from "@/services/reviewApi";

import {
    useSelectedBranch
} from "@/hooks/useSelectedBranch";

import {
    useCart
} from "@/hooks/useCart";

import type {
    MenuCategory,
    MenuProduct
} from "@/types/menu";

import type {
    ProductRatingSummary
} from "@/types/review";


interface ProductRatingState {
    branchId: number;
    summaries: Record<number, ProductRatingSummary>;
}


export default function MenuScreen({deliveryMode = false}: {deliveryMode?: boolean} = {}) {
    const translate = useTranslation();
    const mobileFeatures=useStorefrontFeatures();
    const renderStarted = useRef<number | null>(null);
    const lastCatalog=useRef<{branchId:number;categories:MenuCategory[]}|null>(null);
    const [refreshError,setRefreshError]=useState<string|null>(null);
    const [branchTab, setBranchTab] = useState<"menu" | "details">("menu");

    const {
        branch
    } =
        useSelectedBranch();


    const groupedMenu=mobileFeatures?.contextualStorefrontV2===true&&(mobileFeatures.futuristicStorefrontV2===true||mobileFeatures.checkoutExperienceV2===true);
    const appearance = useBranchMenuAppearance(branch?.id ?? null);
    const branchMeals=useBranchMeals(groupedMenu?branch?.id:undefined);
    const appearanceOrder = useMemo(()=>Object.fromEntries((appearance?.categories ?? []).map(c => [c.id, c.order])),[appearance]);

    const {
        items,
        meals,
        branchId: cartBranchId,
        snapshot: cartSnapshot,
        itemCount,
        addItem,
        increaseQuantity,
        decreaseQuantity,
        replaceCartForBranch
    } =
        useCart();


    const [
        rawCategories,
        setCategories
    ] =
        useState<MenuCategory[]>(
            []
        );
    // Dated availability owns service-hour decisions. A closed current window must not
    // hide ready stock for a later pickup; the branch's manual catalog toggle still applies.
    const categories = useMemo(() => mobileFeatures?.smartAvailability
        ? rawCategories.map(category => ({...category, products: category.products.map(product => ({
            ...product, available: datedMenuAvailable(product)
        }))})) : rawCategories, [rawCategories, mobileFeatures?.smartAvailability]);
    useEffect(() => {
        if (!categories.length || renderStarted.current === null) return;
        const started = renderStarted.current;
        renderStarted.current = null;
        let paint = 0;
        const frame = requestAnimationFrame(() => {paint = requestAnimationFrame(() => reportLoadingStage("MENU_RENDER", started));});
        return () => {cancelAnimationFrame(frame); cancelAnimationFrame(paint);};
    }, [categories]);


    const [
        ratingState,
        setRatingState
    ] =
        useState<ProductRatingState | null>(
            null
        );


    const [
        selectedCategoryId,
        setSelectedCategoryId
    ] =
        useState<number | null>(
            null
        );


    const [
        search,
        setSearch
    ] =
        useState("");


    const [
        loading,
        setLoading
    ] =
        useState(true);


    const [
        loadedBranchId,
        setLoadedBranchId
    ] =
        useState<number | null>(
            null
        );


    const [
        error,
        setError
    ] =
        useState<string | null>(
            null
        );


    const [
        reloadKey,
        setReloadKey
    ] =
        useState(0);

    const branchId = branch?.id;
    const loadKey = branchId === undefined ? null : `${branchId}:${reloadKey}`;
    const [settledLoad, setSettledLoad] = useState<string | null>(null);
    const publishMenuRefresh = useCallback((fresh: MenuCategory[]) => {
        if (branchId === undefined) return;
        lastCatalog.current = {branchId, categories: fresh};
        setCategories(fresh);
        setError(null);
        setRefreshError(null);
    }, [branchId]);
    const reportMenuRefreshFailure = useCallback(() => {
        setRefreshError("The menu could not refresh. Your cart is saved. Prices and availability will be checked before ordering.");
    }, []);
    useMenuServiceRefresh(settledLoad === loadKey ? branchId : undefined,
        rawCategories, setCategories, publishMenuRefresh, reportMenuRefreshFailure);

    const [
        cartNotice,
        setCartNotice
    ] =
        useState<{message:string;success:boolean} | null>(
            null
        );


    const [
        weightProduct,
        setWeightProduct
    ] =
        useState<MenuProduct | null>(
            null
        );


    const cartNoticeTimerRef =
        useRef<number | null>(
            null
        );


    useEffect(
        () => {

            return () => {

                if (
                    cartNoticeTimerRef.current
                    !== null
                ) {

                    window.clearTimeout(
                        cartNoticeTimerRef.current
                    );
                }
            };

        },
        []
    );


    function showCartNotice(productName:string) {showCartMessage(`✓ ${productName} added to cart`,true);}

    function showCartMessage(message:string,success=false) {
        setCartNotice({message,success});


        if (
            cartNoticeTimerRef.current
            !== null
        ) {

            window.clearTimeout(
                cartNoticeTimerRef.current
            );
        }


        cartNoticeTimerRef.current =
            window.setTimeout(
                () => {

                    setCartNotice(
                        null
                    );


                    cartNoticeTimerRef.current =
                        null;

                },
                1600
            );
    }


    useEffect(
        () => {

            if (
                !branch
            ) {

                return;
            }


            const selectedBranch =
                branch;


            const controller =
                new AbortController();


            async function loadMenu() {

                try {

                    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(MENU_READ_RETRY_DEADLINE_MS)]);
                    const result =
                        await retryMenuRead(attempt => getMenu(
                            selectedBranch.id,
                            attempt,
                            catalog => {
                                if (attempt.aborted || (lastCatalog.current?.branchId === selectedBranch.id
                                    && lastCatalog.current.categories.length)) return;
                                renderStarted.current = performance.now();
                                lastCatalog.current={branchId:selectedBranch.id,categories:catalog};
                                setCategories(catalog);
                                setLoadedBranchId(selectedBranch.id);
                                setLoading(false);
                            }
                        ), signal);


                    if (
                        controller.signal.aborted
                    ) {

                        return;
                    }


                    renderStarted.current = performance.now();
                    const current = blockExpiredMenuService(result, performance.now());
                    lastCatalog.current={branchId:selectedBranch.id,categories:current};setRefreshError(null);
                    setCategories(
                        current
                    );

                    // Filters belong to the browsing session, not to a catalog refresh.

                    setError(
                        null
                    );

                    setLoadedBranchId(
                        selectedBranch.id
                    );

                    setLoading(
                        false
                    );


                    const productIds =
                        Array.from(
                            new Set(
                                result.flatMap(
                                    category =>
                                        category.products.map(
                                            product =>
                                                product.id
                                        )
                                )
                            )
                        );


                    if (
                        productIds.length === 0
                    ) {

                        setRatingState(
                            {
                                branchId:
                                    selectedBranch.id,

                                summaries:
                                    {}
                            }
                        );

                        return;
                    }


                    const ratingBatches =
                        Array.from(
                            {
                                length:
                                    Math.ceil(
                                        productIds.length
                                        /
                                        100
                                    )
                            },
                            (_, index) =>
                                productIds.slice(
                                    index * 100,
                                    (index + 1) * 100
                                )
                        );


                    void progressiveBatches(ratingBatches,batch=>getProductRatingSummaries(batch,AbortSignal.any([controller.signal,AbortSignal.timeout(8000)])),(summaries,batch)=>{
                        setRatingState(previous=>{
                            const next={...(previous?.branchId===selectedBranch.id?previous.summaries:{})};
                            // A successful batch is authoritative even when products have no published reviews.
                            for(const productId of batch)delete next[productId];
                            for(const summary of summaries)next[summary.productId]=summary;
                            return {branchId:selectedBranch.id,summaries:next};
                        });
                    },controller.signal).then(()=>{
                        if(!controller.signal.aborted)setRatingState(previous=>previous?.branchId===selectedBranch.id?previous:{branchId:selectedBranch.id,summaries:{}});
                    });

                } catch (exception) {

                    if (
                        controller.signal.aborted
                    ) {

                        return;
                    }


                    console.error(
                        "Unable to load menu:",
                        exception
                    );


                    if(lastCatalog.current?.branchId===selectedBranch.id&&lastCatalog.current.categories.length){
                        setError(null);setRefreshError("The menu could not refresh. Your cart is saved. Prices and availability will be checked before ordering.");setLoadedBranchId(selectedBranch.id);setLoading(false);return;
                    }
                    setCategories([]);
                    setError(
                        exception instanceof Error
                            ? exception.message
                            : "Unable to load menu."
                    );


                    setLoadedBranchId(
                        selectedBranch.id
                    );

                    setLoading(
                        false
                    );
                } finally {
                    if (!controller.signal.aborted) setSettledLoad(loadKey);
                }
            }


            void loadMenu();


            return () => {

                controller.abort();
            };

        },
        [
            branch,
            loadKey
        ]
    );


    const isLoading =
        branch
            ? loading
              ||
              loadedBranchId !== branch.id
            : false;


    const ratingSummaries =
        branch
        &&
        ratingState?.branchId === branch.id
            ? ratingState.summaries
            : {};


    const ratingsLoading =
        Boolean(
            branch
        )
        &&
        ratingState?.branchId !== branch?.id;



    const allProducts =
        useMemo(
            () =>
                categories.flatMap(
                    category =>
                        category.products
                ),
            [
                categories
            ]
        );


    const productQuantities =
        useMemo(
            () => {

                if (
                    !branch
                    ||
                    cartBranchId !== branch.id
                ) {
                    return {};
                }


                return standaloneCartItems({items,meals}).reduce<
                    Record<number, number>
                >(
                    (
                        quantities,
                        item
                    ) => {

                        quantities[
                            item.product.id
                        ] =
                            item.quantity;

                        return quantities;
                    },
                    {}
                );
            },
            [
                branch,
                cartBranchId,
                items, meals
            ]
        );


    const productWeights =
        useMemo(
            () => {

                if (
                    !branch
                    || cartBranchId !== branch.id
                ) {
                    return {};
                }


                return standaloneCartItems({items,meals}).reduce<
                    Record<number, number>
                >(
                    (
                        weights,
                        item
                    ) => {

                        if (
                            item.product.saleMode === "WEIGHT"
                            && item.weightGrams !== null
                        ) {
                            weights[item.product.id] = item.weightGrams;
                        }

                        return weights;
                    },
                    {}
                );
            },
            [
                branch,
                cartBranchId,
                items, meals
            ]
        );


    const effectiveCategoryId =
        useMemo(
            () => {

                if (
                    selectedCategoryId
                    === null
                ) {

                    return null;
                }


                const exists =
                    categories.some(
                        category =>
                            category.id
                            === selectedCategoryId
                    );


                return exists
                    ? selectedCategoryId
                    : null;
            },
            [
                categories,
                selectedCategoryId
            ]
        );


    const selectedCategory =
        useMemo(
            () => {

                if (
                    effectiveCategoryId
                    === null
                ) {

                    return null;
                }


                return categories.find(
                    category =>
                        category.id
                        === effectiveCategoryId
                )
                ?? null;
            },
            [
                categories,
                effectiveCategoryId
            ]
        );


    const phone=usePhoneViewport();
    const phoneMenu=phone===true&&groupedMenu;
    const [campaignPosition,setCampaignPosition]=useState<{key:string;index:number}|null>(null);
    const campaignKey=JSON.stringify([branch?.id,appearance?.banners,categories.map(category=>category.id)]);
    const campaignControls={position:campaignPosition?.key===campaignKey?campaignPosition.index:0,onPositionChange:(index:number)=>setCampaignPosition(previous=>previous?.key===campaignKey&&previous.index===index?previous:{key:campaignKey,index})};
    const favourites=useMenuFavourites(branch?.id);
    const menuParams=useSearchParams();
    const menuQuery=menuParams.toString();
    const savedOnly=menuParams.get("saved")==="1";
    const menuLocation=useRef<{url:URL;state:Record<string,unknown>|null}|null>(null);
    const replaceMenuQuery=useCallback((url:URL)=>{
        history.replaceState({gokulMenuEntry:history.state?.gokulMenuEntry}, "", url);
        menuLocation.current={url,state:history.state};
    },[]);
    function changeMenuSelection({saved = false, categoryId = null, family = null}: {
        saved?: boolean; categoryId?: number | null; family?: string | null;
    } = {}) {
        const url = new URL(location.href);
        url.searchParams.delete("q");
        if (saved) {
            url.searchParams.set("saved", "1");
            url.searchParams.delete("category");
            url.searchParams.delete("browse");
            setSearch("");
            setSelectedCategoryId(null);
            setMobileCategories([]);
            setBrowseCategory(null);
            setMaximumPrice(null);
            setPortionsOnly(false);
        } else {
            url.searchParams.delete("saved");
            if (usesDirectOrderingHome(mobileFeatures)) {
                if (categoryId === null) url.searchParams.delete("category");
                else url.searchParams.set("category", String(categoryId));
                if (family) url.searchParams.set("browse", family);
                else url.searchParams.delete("browse");
            }
        }
        if (url.href !== location.href) replaceMenuQuery(url);
    }

    const [browseCategory,setBrowseCategory]=useState<{branchId:number;id:number}|null|undefined>(undefined);
    const initialCategoryId=browseCategory===undefined?(effectiveCategoryId??undefined):undefined;
    const explicitBrowseId=browseCategory?.branchId===branch?.id?browseCategory?.id:undefined;
    const activeBrowseId=explicitBrowseId??(phoneMenu?initialCategoryId:undefined);
    const activeBrowse=categories.find(c=>c.id===activeBrowseId);
    const desktopFamily=usesDirectOrderingHome(mobileFeatures)&&!phoneMenu&&explicitBrowseId!==undefined&&effectiveCategoryId===null&&activeBrowse
        ? menuFamily(activeBrowse.name) : null;
    const retailBrowse=phoneMenu&&!!activeBrowse&&/snack|dairy|drink|beverage|biscuit|namkeen/i.test(activeBrowse.name);
    const [mobileCategories,setMobileCategories]=useState<number[]|null>(null);
    const [maximumPrice,setMaximumPrice]=useState<number|null>(null);
    const [portionsOnly,setPortionsOnly]=useState(false);
    const [restoreScroll,setRestoreScroll]=useState<{branchId:number;y:number}|null>(null);
    const [restoredBrowse,setRestoredBrowse]=useState<{branchId:number;entryId:string}|null>(null);
    // Keep a search entered before saved browsing state finishes restoring.
    const searchEditedBranch=useRef<number|null>(null);
    const savedBrowse=useRef<{branchId:number;entryId:string;value:MenuBrowseState}|null>(null);
    const saveActiveBrowse=useRef<(() => void)|null>(null);
    const [menuTraversal,setMenuTraversal]=useState(0);
    useEffect(()=>{
        const onPopState=()=>{
            if(location.pathname!=="/menu")return;
            const previous=menuLocation.current;
            const next=new URL(location.href);
            const entryId=history.state?.gokulMenuEntry;
            const fragmentOnly=previous?.url.pathname===next.pathname&&previous.url.search===next.search&&previous.url.hash!==next.hash;
            const keepBrowsing=fragmentOnly&&restoredBrowse&&(entryId==null||entryId===restoredBrowse.entryId);
            // Native anchors create entries without state. Carry the router state into those entries too.
            if(keepBrowsing&&entryId==null)history.replaceState({...previous.state,...history.state,gokulMenuEntry:restoredBrowse.entryId},"");
            menuLocation.current={url:next,state:history.state};
            if(!keepBrowsing)setMenuTraversal(current=>current+1);
        };
        window.addEventListener("popstate",onPopState);
        return()=>window.removeEventListener("popstate",onPopState);
    },[restoredBrowse]);
    useEffect(()=>{
        menuLocation.current={url:new URL(location.href),state:history.state};
        if(!branch||loadedBranchId!==branch.id)return;
        // A same-page link can replace the active history entry without remounting the menu.
        const previousEntry=history.state?.gokulMenuEntry;
        if(restoredBrowse?.branchId===branch.id&&restoredBrowse.entryId===previousEntry)return;
        saveActiveBrowse.current?.();
        const entryId=typeof previousEntry==="string"?previousEntry:crypto.getRandomValues(new Uint32Array(4)).join("-");
        if (entryId!==previousEntry) {
            history.replaceState({...history.state,gokulMenuEntry:entryId},"",location.href);
            menuLocation.current={url:new URL(location.href),state:history.state};
        }
        const storage=browserMenuStorage();
        const entry=readMenuBrowseEntry(storage,branch.id,entryId);
        const parameters=new URLSearchParams(location.search);
        const wantsSaved=parameters.get("saved")==="1";
        const categoryParam=parameters.get("category");
        const familyParam=parameters.get("browse");
        const requestedSearch=parameters.get("q")?.trim().slice(0,100)??"";
        const explicit=wantsSaved||categoryParam!==null||familyParam!==null||!!requestedSearch;
        const ids=new Set(categories.map(category=>category.id));
        const saved=entry??(!explicit?readMenuBrowse(storage,branch.id):null);
        const familyCategory=wantsSaved||!familyParam?undefined:categories.find(category=>
            familyParam==="1"?category.id===Number(categoryParam):menuFamily(category.name)===familyParam);
        const destination=wantsSaved||familyCategory?null:explicit?Number(categoryParam):saved?.categoryId??null;
        const selected=destination && ids.has(destination) ? destination : null;
        const matchingSelection=familyCategory ? entry?.browseId===familyCategory.id
            : entry?.categoryId===selected || (entry?.categories?.length===1&&entry.categories[0]===selected);
        const preferences=!explicit||(!wantsSaved&&matchingSelection)?saved:null;
        if(searchEditedBranch.current!==branch.id)setSearch(preferences?.search??requestedSearch);
        searchEditedBranch.current=null;
        // eslint-disable-next-line react-hooks/set-state-in-effect
        setSelectedCategoryId(selected);
        setMobileCategories(explicit?(selected!==null?[selected]:[]):preferences?.categories?.filter(id=>ids.has(id))??null);
        setMaximumPrice(preferences?.maximum??null);setPortionsOnly(!!preferences?.portions);
        setBrowseCategory(familyCategory ? {branchId:branch.id,id:familyCategory.id}
            : !explicit&&preferences?(preferences.browseId&&ids.has(preferences.browseId)?{branchId:branch.id,id:preferences.browseId}:null):undefined);
        setRestoredBrowse({branchId:branch.id,entryId});
        setRestoreScroll({branchId:branch.id,y:preferences?.scrollY??0});
    },[branch,loadedBranchId,categories,restoredBrowse,menuQuery,menuTraversal]);
    useEffect(()=>{
        if(!restoreScroll||restoreScroll.branchId!==loadedBranchId)return;
        let second=0,cancelled=false;const cancel=()=>{cancelled=true;};
        const events=["pointerdown","keydown","wheel","touchstart"];
        events.forEach(event=>window.addEventListener(event,cancel,{capture:true,passive:true}));
        const first=requestAnimationFrame(()=>{second=requestAnimationFrame(()=>{if(!cancelled)window.scrollTo({top:restoreScroll.y,behavior:"instant"});});});
        return()=>{cancelAnimationFrame(first);cancelAnimationFrame(second);events.forEach(event=>window.removeEventListener(event,cancel,true));};
    },[restoreScroll,loadedBranchId]);
    useEffect(()=>{
        if(branch&&restoredBrowse?.branchId===branch.id)savedBrowse.current={...restoredBrowse,value:{savedAt:Date.now(),search,categoryId:selectedCategoryId,categories:mobileCategories,maximum:maximumPrice,portions:portionsOnly,browseId:browseCategory?.branchId===branch.id?browseCategory.id:null,scrollY:window.scrollY}};
    },[branch,restoredBrowse,search,selectedCategoryId,mobileCategories,maximumPrice,portionsOnly,browseCategory]);
    useEffect(()=>{
        if(!branch||restoredBrowse?.branchId!==branch.id)return;
        const {branchId:id,entryId}=restoredBrowse;
        const storage=browserMenuStorage();
        let y=readMenuBrowseEntry(storage,id,entryId)?.scrollY??window.scrollY;
        const save=()=>{
            const current=savedBrowse.current;
            if(current?.branchId!==id||current.entryId!==entryId)return;
            const snapshot={...current.value,savedAt:Date.now(),scrollY:y};
            writeMenuBrowse(storage,id,snapshot);
            writeMenuBrowseEntry(storage,id,entryId,snapshot);
        };
        const scroll=()=>{y=window.scrollY;};
        saveActiveBrowse.current=save;
        window.addEventListener("scroll",scroll,{passive:true});window.addEventListener("pagehide",save);
        return()=>{
            save();
            saveActiveBrowse.current=null;
            window.removeEventListener("scroll",scroll);
            window.removeEventListener("pagehide",save);
        };
    },[branch,restoredBrowse]);
    const [portionSnapshot,setPortionSnapshot]=useState<{branchId:number;groups:PortionGroup[]}|null>(null);
    const [portionFailure, setPortionFailure] = useState<string | null>(null);
    const portionGroups=useMemo(()=>portionSnapshot?.branchId===branch?.id?portionSnapshot?.groups??[]:[],[portionSnapshot,branch?.id]);
    useEffect(() => {
        if (!groupedMenu || branchId === undefined || loadKey === null) return;
        const controller = new AbortController();
        const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(MENU_READ_RETRY_DEADLINE_MS)]);
        void retryMenuRead(attempt => apiClient<{groups: PortionGroup[]}>(
            `/api/menu/portion-groups?branchId=${branchId}`, {signal: attempt}
        ), signal).then(value => {
            if (controller.signal.aborted) return;
            const groups = Array.isArray(value?.groups) ? value.groups.filter(group =>
                typeof group?.key === "string" && typeof group.title === "string"
                && Array.isArray(group.choices) && group.choices.every(choice =>
                    Number.isSafeInteger(choice?.productId) && typeof choice.label === "string"
                )
            ) : [];
            setPortionSnapshot({branchId, groups});
            setPortionFailure(null);
        }).catch(() => {
            if (!controller.signal.aborted) setPortionFailure(loadKey);
        });
        return () => controller.abort();
    }, [groupedMenu, branchId, loadKey]);
    const menuRefreshNotice = refreshError ?? (groupedMenu && !error && portionFailure !== null
        && portionFailure === loadKey && portionSnapshot?.branchId !== branchId
        ? "Dish sizes could not load. Try again to group them." : null);
    const deliveryProducts = useMemo(() => rawCategories.flatMap(category=>category.products), [rawCategories]);
    const deliveryPreview = useDeliveryMenuPreview(deliveryMode && settledLoad === loadKey, branchId, deliveryProducts, mobileFeatures?.plannedDeliveryProduction);
    const deliveryChange = useRef<AbortController | null>(null);
    const [deliveryBusyId, setDeliveryBusyId] = useState<number|null>(null);
    useEffect(() => () => {deliveryChange.current?.abort();}, [branchId,deliveryMode]);
    const pickupCheck = useDateAvailability(allProducts, !deliveryMode);
    // Delivery has its own authoritative dated cart/stock quote. Pickup previews must not block it.
    const dateAware = !deliveryMode && !!pickupCheck.features?.smartAvailability;
    const pickupChecking = dateAware && (pickupCheck.pickupRequired || pickupCheck.findingSoonest || !pickupCheck.items || !!pickupCheck.error || !!pickupCheck.automaticError);
    const pickupStatusMessage = deliveryMode ? "" : pickupCheck.error || pickupCheck.automaticError ? "Pickup check failed. Please retry."
        : pickupCheck.pickupRequired&&!pickupCheck.findingSoonest ? "Choose pickup time to add" : "";
    const pickupStockById=useMemo(()=>new Map(pickupCheck.items?.map(item=>[item.productId,item])),[pickupCheck.items]);
    const pickupAllows = (id:number) => deliveryMode ? deliveryPreview.allows(id) : !dateAware || !!pickupCheck.intent.selection && pickupCheck.intent.pickupRaw === getPickupSlotSnapshot() && pickupIsFresh(pickupCheck.intent.selection,new Date()) && !pickupCheck.findingSoonest && !pickupChecking && performance.now() < (pickupCheck.deadline ?? Infinity) && pickupStockById.get(id)?.available === true;
    const [availableOnly,setAvailableOnly]=useState(false);
    const filterByPickup = availableOnly && dateAware;
    // The menu may keep showing an earlier preview while cart quantities refresh.
    // Filter only from the current response; per-item results already account for
    // the selected slot without blocking every dish when a cart item has an issue.
    const pickupFilterReady = !!pickupCheck.intent.selection && !!pickupCheck.data && !pickupChecking
        && pickupCheck.intent.pickupRaw === getPickupSlotSnapshot()
        && pickupIsFresh(pickupCheck.intent.selection,new Date());
    const availablePickupIds = useMemo(() => filterByPickup
        ? new Set(pickupFilterReady ? pickupCheck.items?.filter(item=>item.available).map(item=>item.productId) : [])
        : null, [filterByPickup,pickupFilterReady,pickupCheck.items]);
    const visibleMeals = useMemo(() => {
        if (deliveryMode) return [];
        if (!filterByPickup) return branchMeals;
        if (!pickupFilterReady) return [];
        return branchMeals.filter(meal => mealCanBeBuilt(meal,
            mealProductsForPickup(meal,allProducts,1,pickupCheck.items,false,true)));
    }, [deliveryMode,filterByPickup,pickupFilterReady,branchMeals,allProducts,pickupCheck.items]);
    const pickupFilter = dateAware
        ? {checked:availableOnly,onChange:setAvailableOnly} : undefined;
    const catalogForResults = useMemo(() => deliveryMode ? (deliveryPreview.ids ? allProducts.filter(product=>deliveryPreview.ids?.has(product.id)).map(product=>({...product,available:true})) : []) : availablePickupIds
        ? allProducts.filter(product=>product.available && availablePickupIds.has(product.id))
        : allProducts, [allProducts,availablePickupIds,deliveryMode,deliveryPreview.ids]);
    const filteredProducts =
        useMemo(
            () => {

                const query =
                    search
                        .trim()
                        .toLowerCase();


                return catalogForResults.filter(
                    product => {

                        const categoryMatch = phoneMenu&&mobileCategories!==null ? !mobileCategories.length||mobileCategories.includes(product.categoryId) :
                            effectiveCategoryId
                            === null
                            ||
                            product.categoryId
                            === effectiveCategoryId;


                        const searchMatch =
                            matchesMenuSearch(product,query);


                        return (
                            categoryMatch
                            && (!desktopFamily||menuFamily(product.categoryName)===desktopFamily)
                            && (!groupedMenu||!savedOnly||favourites.ids.includes(product.id))
                            && (!phoneMenu||!!query||!activeBrowse||(menuFamily(product.categoryName)===menuFamily(activeBrowse.name)))
                            &&
                            searchMatch
                            && (!phoneMenu||matchesMobileFilters(product,null,maximumPrice,portionsOnly,portionGroups))
                        );
                    }
                );
            },
            [
                catalogForResults,
                effectiveCategoryId,
                search,phoneMenu,mobileCategories,maximumPrice,portionsOnly,portionGroups,activeBrowse,desktopFamily,groupedMenu,savedOnly,favourites.ids
            ]
        );


    const menuOrderableIds = useMemo(() => deliveryMode ? deliveryPreview.ids : dateAware
        ? pickupChecking ? null : new Set(pickupCheck.items?.filter(item=>item.available).map(item=>item.productId))
        : new Set(allProducts.filter(product=>product.available).map(product=>product.id)),
    [dateAware,pickupCheck.items,pickupChecking,allProducts,deliveryMode,deliveryPreview.ids]);
    const menuSections=useMemo(()=>{
        const sections=phoneMenu&&retailBrowse?retailCollections(categories,filteredProducts):groupMenuProducts(categories,filteredProducts);
        if(!groupedMenu)return sections.sort((a,b)=>(appearanceOrder[a.id]??10000)-(appearanceOrder[b.id]??10000));
        const query=normalizeMenuSearch(search);
        const searchRanks=new Map(filteredProducts.map(product=>[product.id,menuSearchRank(product.name,query)]));
        const relevance=(product:MenuProduct)=>searchRanks.get(product.id)??0;
        const orderRank=(product:MenuProduct)=>menuOrderableIds&&(!product.available||!menuOrderableIds.has(product.id))?1:0;
        const ranked=sections.map(section=>{
            section.products.sort((a,b)=>relevance(a)-relevance(b)||orderRank(a)-orderRank(b));
            return {section,match:relevance(section.products[0]),blocked:!section.products.some(product=>orderRank(product)===0)};
        });
        // A precise search stays above a looser match, even when it needs another pickup.
        return ranked.sort((a,b)=>a.match-b.match||Number(a.blocked)-Number(b.blocked)
            || (appearanceOrder[a.section.id]??10000)-(appearanceOrder[b.section.id]??10000)).map(value=>value.section);
    },[phoneMenu,retailBrowse,categories,filteredProducts,groupedMenu,appearanceOrder,search,menuOrderableIds]);

    useEffect(()=>{if(!branch||!new URLSearchParams(window.location.search).has("mealEdit"))return;queueMicrotask(()=>{setSearch("");setSelectedCategoryId(null);setMobileCategories([]);setMaximumPrice(null);setPortionsOnly(false);setBrowseCategory(null);const url=new URL(location.href);url.searchParams.delete("saved");url.searchParams.delete("category");url.searchParams.delete("browse");replaceMenuQuery(url);});},[branch,replaceMenuQuery]);

    const [browseScroll,setBrowseScroll]=useState<{branchId:number;id:number;revision:number}|null>(null);
    const completedBrowseScroll=useRef<object|null>(null);
    function browseMenu(id:number|null){
        const category=categories.find(item=>item.id===id);
        changeMenuSelection({family:category?menuFamily(category.name):null});
        if (usesDirectOrderingHome(mobileFeatures)) setSelectedCategoryId(null);
        setBrowseCategory(id===null||!branch?null:{branchId:branch.id,id});
        setMobileCategories([]);setMaximumPrice(null);setPortionsOnly(false);setSearch("");
        setBrowseScroll(previous=>id===null||!branch?null:{branchId:branch.id,id,revision:(previous?.revision??0)+1});
    }
    function jumpMenuCategory(id:number|null){
        changeMenuSelection({categoryId:id});
        setBrowseCategory(null);setSelectedCategoryId(id);setMobileCategories(id===null?[]:[id]);
        setMaximumPrice(null);setPortionsOnly(false);setSearch("");
        if(branch)setBrowseScroll(previous=>({branchId:branch.id,id:id??0,revision:(previous?.revision??0)+1}));
    }
    // Scroll only after React has committed the cleared search and destination collection.
    useEffect(()=>{
        if(!browseScroll||completedBrowseScroll.current===browseScroll||browseScroll.branchId!==branch?.id)return;
        const frame=requestAnimationFrame(()=>{
            const section=document.getElementById(browseScroll.id===0?"gokul-menu-items":`menu-category-${browseScroll.id}`);
            if(!section)return;
            completedBrowseScroll.current=browseScroll;
            const disclosure=section.querySelector("details");if(disclosure)disclosure.open=true;
            const toolbar=document.querySelector<HTMLElement>(".mobile-menu-sticky-tools");
            if(phoneMenu&&toolbar)measureMenuToolbar(toolbar);
            section.scrollIntoView({block:"start",behavior:matchMedia("(prefers-reduced-motion: reduce)").matches?"instant":"smooth"});
        });
        return()=>cancelAnimationFrame(frame);
    },[phoneMenu,browseScroll,branch?.id,filteredProducts]);

    const [searchDestination,setSearchDestination]=useState<{branchId:number;productId:number}|null>(null);
    function goToSearchDish(product:MenuProduct){
        if(!branch)return;
        clearFilters();
        searchEditedBranch.current=branch.id;
        setSearch(product.name);
        setSearchDestination({branchId:branch.id,productId:product.id});
    }
    useLayoutEffect(()=>{
        if(!searchDestination||searchDestination.branchId!==branch?.id)return;
        const frame=requestAnimationFrame(()=>{
            const anchor=document.getElementById(`gokul-product-${searchDestination.productId}`);
            const target=anchor?.closest<HTMLElement>("[data-menu-product-card]");
            if(!target)return;
            const category=target.closest(".menu-category-disclosure");
            if(category instanceof HTMLDetailsElement)category.open=true;
            target.focus({preventScroll:true});
            target.scrollIntoView({block:"center",behavior:"instant"});
        });
        return()=>cancelAnimationFrame(frame);
    },[searchDestination,branch?.id]);

    const hasActiveFilters =
        filterByPickup ||
        (groupedMenu&&savedOnly) ||
        desktopFamily!==null ||
        search.trim().length > 0
        ||
        (phoneMenu ? (!!(mobileCategories??(effectiveCategoryId===null?[]:[effectiveCategoryId])).length || maximumPrice!==null || portionsOnly) : effectiveCategoryId !== null);

    function fitsKnownPickupStock(id:number,weightGrams?:number) {
        if(!dateAware)return true;
        const limit=pickupStockById.get(id)?.availableQuantity;
        if(limit==null||!Number.isFinite(limit))return true;
        const cart=parseCart(getCartSnapshot());
        const line=cart.branchId===branch?.id?cart.items.find(item=>item.product.id===id):undefined;
        if(weightGrams!==undefined){
            const included=line&&cart.meals?.length
                ? (line.weightGrams??0)-(standaloneCartItems(cart).find(item=>item.product.id===id)?.weightGrams??0)
                : 0;
            return included+weightGrams<=limit;
        }
        const amount=line?.product.saleMode==="WEIGHT"?(line.weightGrams??line.product.minimumWeightGrams??250)+(line.product.weightStepGrams??50):(line?.quantity??0)+1;
        return amount<=limit;
    }

    function validateMenuBranch(branchId: number): string | null {
        const snapshot = getMatchingStoredBranchSnapshot(branchId);
        if (snapshot === null) showCartMessage("Your branch or pickup changed. Review it and try again.");
        return snapshot;
    }

    async function commitDeliveryChange(product: MenuProduct, weightGrams?: number, increment = false) {
        if (!branch) return;
        if (!deliveryPreview.allows(product.id)) {showCartMessage("Delivery availability has changed. Please check again.");deliveryPreview.retry();return;}
        if (deliveryChange.current) {showCartMessage("Checking your previous cart change. Please wait.");return;}
        const snapshot = getCartSnapshot();
        const live = parseCart(snapshot);
        if (live.meals?.length) {showCartMessage("Meals support pickup only.");return;}
        const selectedBranch = validateMenuBranch(branch.id);
        if (selectedBranch === null) return;
        const next = prospectiveDeliveryCart(live, branch.id, product, weightGrams, increment);
        if (!next) {showCartMessage("This item changed. Review your cart and try again.");return;}
        const requested = next.items.map(line=>({
            productId:line.product.id,quantity:line.product.saleMode==="WEIGHT"?null:line.quantity,
            weightGrams:line.product.saleMode==="WEIGHT"?line.weightGrams:null
        }));
        const controller = new AbortController();
        deliveryChange.current = controller;
        setDeliveryBusyId(product.id);
        const cartIsCurrent = () => getCartSnapshot() === snapshot
            && getMatchingStoredBranchSnapshot(branch.id) === selectedBranch && deliveryPreview.allows(product.id);
        try {
            const valid = await deliveryPreview.verifyCart(requested,controller.signal,cartIsCurrent);
            if (controller.signal.aborted) return;
            if (getCartSnapshot()!==snapshot || validateMenuBranch(branch.id)!==selectedBranch || !deliveryPreview.allows(product.id)) {
                showCartMessage("Your order changed. Review your cart and try again.");return;
            }
            if (!valid) {showCartMessage("This quantity or combination cannot be delivered together. Review your cart or choose another time.");return;}
            if (live.branchId!==null && live.branchId!==branch.id && live.items.length &&
                !window.confirm(translate("Your cart contains items from another branch. Clear it and start a new order from {branch}?").replace("{branch}",branch.name))) return;
            if (getCartSnapshot()!==snapshot || validateMenuBranch(branch.id)!==selectedBranch || !deliveryPreview.allows(product.id)) return;
            const anchor=document.getElementById(`gokul-product-${product.id}`);
            const anchorTop=anchor?.getBoundingClientRect().top;
            saveCart(next);
            requestAnimationFrame(()=>{
                if(anchor?.isConnected&&anchorTop!==undefined){
                    const delta=anchor.getBoundingClientRect().top-anchorTop;
                    if(Math.abs(delta)>1)window.scrollBy({top:delta,behavior:"instant"});
                }
            });
            setLastAdded(product.id);
            showCartNotice(product.name);
        } catch {
            if(!controller.signal.aborted)showCartMessage(cartIsCurrent()
                ? "Couldn’t check delivery availability. Try again." : "Your order changed. Review your cart and try again.");
        } finally {
            if(deliveryChange.current===controller){deliveryChange.current=null;setDeliveryBusyId(null);}
        }
    }

    const guardedIncrease = async (id:number) => {
        try {
            const product = catalogForResults.find(item => item.id === id);
            if (deliveryMode && !deliveryPreview.allows(id)) {showCartMessage("Delivery availability has changed. Please check again.");deliveryPreview.retry();return;}
            if(!branch||!product?.available||(!deliveryMode && performance.now() >= (menuServiceDeadline(product) ?? Infinity))
                ||validateMenuBranch(branch.id)===null||!pickupAllows(id))return;
            if(!fitsKnownPickupStock(id)){showCartMessage("No more available for this pickup.");return;}
            if (deliveryMode) {await commitDeliveryChange(product,undefined,true);return;}
            increaseQuantity(id,branch.id);
        }
        catch {showCartMessage("Couldn’t update your cart. Try again.");}
    };
    const guardedDecrease = (id:number) => {
        if(!branch)return;
        try {
            if(validateMenuBranch(branch.id)===null)return;
            decreaseQuantity(id,branch.id);
        }
        catch {showCartMessage("Couldn’t update your cart. Try again.");}
    };
    const [mealShelfHost,setMealShelfHost]=useState<HTMLDivElement|null>(null);
    const pickupGrid = (products:MenuProduct[],afterLeadingRows?:ReactNode) => <ProductGrid deliveryBusyId={deliveryBusyId} afterLeadingRows={afterLeadingRows} pairingSeed={pairingSeed} pairing={retailBrowse?null:pairing}
        portionGroups={groupedMenu?portionGroups:undefined} catalogProducts={catalogForResults} compactGroups={phoneMenu}
        refined={pickupCheck.features?.contextualStorefrontV2 === true} pickupItems={deliveryMode ? undefined : pickupCheck.items}
        pickupChecking={pickupChecking} pickupStatusMessage={pickupStatusMessage} dateAware={!!dateAware} products={products}
        ratingSummaries={ratingSummaries} ratingsLoading={ratingsLoading} quantities={productQuantities} weights={productWeights}
        onIncrease={guardedIncrease} onDecrease={guardedDecrease} onAdd={handleAddToCart}/>;
    const [lastAdded,setLastAdded]=useState<number|null>(null);
    const pairingSeed=lastAdded??items.at(-1)?.product.id;
    const basketPickup = useMemo(()=>{
        if(!dateAware||!pickupCheck.intent.selection)return "unknown";
        if(pickupCheck.error||pickupCheck.automaticError)return "failed";
        const decisions=new Map(pickupCheck.items?.map(item=>[item.productId,item.available]));
        if(pickupCheck.selectionUnavailable||items.some(item=>decisions.get(item.product.id)===false))return "blocked";
        return pickupCheck.data&&!pickupChecking&&items.every(item=>decisions.get(item.product.id)===true)?"ready":"unknown";
    },[dateAware,pickupCheck.intent.selection,pickupCheck.items,pickupCheck.selectionUnavailable,pickupCheck.data,pickupCheck.error,pickupCheck.automaticError,pickupChecking,items]);
    const pairing=!deliveryMode&&phoneMenu&&mobileFeatures?.pickupAddOns&&branch&&items.some(i=>i.product.id===pairingSeed)&&!filterByPickup&&filteredProducts.some(p=>p.id===pairingSeed)?<div className="mobile-menu-pairing-slot"><MobileMenuSuggestions seedProduct={allProducts.find(p=>p.id===pairingSeed)} pairings={appearance?.pairings} onPairingAdded={()=>setLastAdded(pairingSeed??null)} branchId={branch.id} products={allProducts} groups={portionGroups} pickupItems={deliveryMode ? undefined : pickupCheck.items} basketPickup={basketPickup}/></div>:null;

    const weightPickup = useRef("");
    const [weightNotice,setWeightNotice]=useState<string|null>(null);
    function handleAddToCart(
        product: MenuProduct
    ) {

        if (deliveryMode && !deliveryPreview.allows(product.id)) {showCartMessage("Delivery availability has changed. Please check again.");deliveryPreview.retry();return;}
        if (!product.available || !pickupAllows(product.id)) return;
        if (product.saleMode === "WEIGHT") {
            weightPickup.current=getPickupSlotSnapshot();
            setWeightNotice(null);
            setWeightProduct(product);
            return;
        }

        commitAddToCart(product);
    }


    async function commitAddToCart(product:MenuProduct,weightGrams?:number) {
        try {
            if (deliveryMode) {await commitDeliveryChange(product,weightGrams);return;}
            writeMenuCart(product,weightGrams);
        }
        catch {showCartMessage("Couldn’t update your cart. Try again.");}
    }

    function writeMenuCart(
        product: MenuProduct,
        weightGrams?: number
    ) {

        if (
            !branch
        ) {

            return;
        }


        const anchor=document.getElementById(`gokul-product-${product.id}`);
        const anchorTop=anchor?.getBoundingClientRect().top;
        // Adding/moving the inline rail must not dislodge the control the customer tapped.
        requestAnimationFrame(()=>{
            if(anchor?.isConnected&&anchorTop!==undefined){
                const delta=anchor.getBoundingClientRect().top-anchorTop;
                if(Math.abs(delta)>1)window.scrollBy({top:delta,behavior:"instant"});
            }
        });

        if (weightGrams && dateAware && weightPickup.current!==getPickupSlotSnapshot()) {showCartMessage("Pickup changed. Review the displayed time before adding.");return;}
        const liveProduct=catalogForResults.find(item=>item.id===product.id);
        if(!liveProduct?.available || (!deliveryMode && performance.now() >= (menuServiceDeadline(liveProduct) ?? Infinity)) || !pickupAllows(product.id)){setWeightProduct(null);showCartMessage(liveProduct?.serviceAvailability?.message??"This item is currently unavailable.");return;}
        if(!fitsKnownPickupStock(product.id,weightGrams)){showCartMessage("No more available for this pickup.");return;}
        const selectedBranch = validateMenuBranch(branch.id);
        if (selectedBranch === null) return;
        const result =
            addItem(
                liveProduct,
                branch.id,
                weightGrams
            );


        if (
            result === "added"
        ) {

            setLastAdded(product.id);
            showCartNotice(
                product.name
            );

            return;
        }


        if (
            result === "branch-mismatch"
        ) {

            if (getCartSnapshot() !== cartSnapshot) {
                showCartMessage("Your cart changed. Review it and try again.");
                return;
            }

            const confirmedPickup = getPickupSlotSnapshot();
            if (!window.confirm(translate("Your cart contains items from another branch. Clear it and start a new order from {branch}?").replace("{branch}", branch.name))) return;

            if (getStoredBranchSnapshot() !== selectedBranch || getPickupSlotSnapshot() !== confirmedPickup) {
                showCartMessage("Your branch or pickup changed. Review it and try again.");
                return;
            }
            if (!replaceCartForBranch(liveProduct, branch.id, weightGrams, cartSnapshot)) {
                showCartMessage("Your cart changed. Review it and try again.");
                return;
            }

            setLastAdded(product.id);
            showCartNotice(
                product.name
            );
        }
    }


    function handleWeightConfirm(
        product: MenuProduct,
        weightGrams: number
    ) {
        const live=catalogForResults.find(item=>item.id===product.id);
        if(live?.available&&live.saleMode==="WEIGHT"){
            if(live.price!==product.price||live.minimumWeightGrams!==product.minimumWeightGrams||live.weightStepGrams!==product.weightStepGrams){
                setWeightProduct(live);
                setWeightNotice("This item changed. Review the price and quantity, then confirm again.");
                return;
            }
            if(!fitsKnownPickupStock(product.id,weightGrams)){
                setWeightNotice("Choose a smaller amount for this pickup.");
                return;
            }
        }else if(live?.available){
            setWeightNotice("This item changed. Close this window and select it again.");
            return;
        }
        setWeightProduct(null);
        commitAddToCart(product, weightGrams);
    }


    function retryMenu() {

        if(!categories.length)setLoading(true);

        setError(
            null
        );

        setReloadKey(
            current =>
                current + 1
        );
    }


    function clearFilters() {
        setAvailableOnly(false);
        changeMenuSelection();
        setBrowseCategory(null);setBrowseScroll(null);setMobileCategories([]); setMaximumPrice(null); setPortionsOnly(false);

        setSearch(
            ""
        );

        setSelectedCategoryId(
            null
        );
    }


    if (
        !branch
    ) {

        return (
            <section
                className="
                    mx-auto
                    max-w-lg
                    py-6
                "
            >

                <div
                    className="
                        rounded-3xl
                        border
                        border-[#eadfd6]
                        bg-white
                        px-6
                        py-12
                        text-center
                        shadow-sm
                    "
                >

                    <div
                        aria-hidden="true"
                        className="
                            mx-auto
                            flex
                            h-16
                            w-16
                            items-center
                            justify-center
                            rounded-full
                            bg-[#fff4e5]
                            text-3xl
                        "
                    >
                        📍
                    </div>


                    <p
                        className="
                            mt-5
                            text-xs
                            font-semibold
                            uppercase
                            tracking-[0.14em]
                            text-[#c88a20]
                        "
                    >
                        <T text="Pickup location required" /></p>


                    <h1
                        className="
                            mt-2
                            text-2xl
                            font-bold
                            tracking-tight
                            text-[#241715]
                        "
                    >
                        <T text="Select your pickup branch" /></h1>


                    <p
                        className="
                            mx-auto
                            mt-3
                            max-w-sm
                            text-sm
                            leading-6
                            text-[#756763]
                        "
                    >
                        <T text="Your branch determines which products, prices and pickup options are available." /></p>


                    {usesDirectOrderingHome(mobileFeatures) ? <div className="mt-6"><BranchSelector destination="stay" /></div> : <Link
                        href="/"
                        className="
                            mt-6
                            inline-flex
                            min-h-12
                            items-center
                            justify-center
                            rounded-xl
                            bg-[#7a1625]
                            px-6
                            text-sm
                            font-bold
                            text-white!
                            transition

                            hover:bg-[#5d0f1b]
                            active:scale-[0.98]
                        "
                    >
                        <T text="Choose Branch" /><LinkFeedback /></Link>}

                </div>

            </section>
        );
    }


    if (isLoading) return <section className="menu-loading-shell" aria-label={translate("Loading menu")} aria-busy="true">{groupedMenu ? <div className="customer-menu-loading menu-inline-loading" role="status"><h1><T text="Loading menu"/></h1><p><T text="Loading dishes. Your cart is saved."/></p></div> : <><h1><T text="Your branch menu"/></h1><BrandLoading compact className="customer-menu-loading" label="Loading menu" detail="Loading dishes. Your cart and pickup are saved."/></>}<ProductSkeletonGrid/></section>;

    return (
        <MenuExperience branchId={branch?.id} products={allProducts} enabled={groupedMenu}>
        <>

            <section
                className={`
                    ${phoneMenu?"menu-products-first":""}
                    ${pickupCheck.features?.contextualStorefrontV2 ? "gokul-editorial-menu" : ""}
                    ${branchTab === "details" ? "branch-details-active" : ""}
                    mx-auto
                    max-w-295
                    future-menu-width

                    ${
                        itemCount > 0
                            ? "pb-48"
                            : "pb-8"
                    }
                `}
            >

                {pickupCheck.features?.contextualStorefrontV2 && <BranchMenuGallery deliveryMode={deliveryMode} branch={branch} products={deliveryMode?catalogForResults:allProducts} activeTab={branchTab} onTabChange={setBranchTab} />}

                {!pickupCheck.features?.contextualStorefrontV2 && deliveryMode && <header className="rounded-2xl border border-[#ded2d5] bg-white px-4 py-3">
                    <h1 className="text-xl font-bold tracking-tight text-[#241715]"><T text="Your delivery menu"/></h1>
                    <div className="mt-1 flex flex-wrap items-center justify-between gap-x-3 gap-y-1 text-sm">
                        <div className="min-w-0 text-[#4b4b50]"><span><T text="Ordering from"/></span> <strong className="text-[#241715]">{branch.name}</strong></div>
                        <Link href="/" className="inline-flex min-h-11 items-center font-semibold text-[#8b1238]"><T text="Change branch"/><LinkFeedback/></Link>
                    </div>
                </header>}
                {!pickupCheck.features?.contextualStorefrontV2&&!deliveryMode&&<header
                    className="
                        overflow-hidden
                        rounded-3xl
                        border
                        border-[#eadfd6]
                        bg-white
                        p-5
                        shadow-sm
                        sm:p-6
                    "
                >

                    {!pickupCheck.features?.contextualStorefrontV2 && <div
                        className="
                            flex
                            flex-col
                            gap-5
                            sm:flex-row
                            sm:items-start
                            sm:justify-between
                        "
                    >

                        <div>

                            <p
                                className="
                                    text-xs
                                    font-semibold
                                    uppercase
                                    tracking-[0.16em]
                                    text-[#c88a20]
                                "
                            >
                                <T text="Freshly prepared" /></p>


                            <h1
                                className="
                                    mt-2
                                    text-3xl
                                    font-bold
                                    tracking-tight
                                    text-[#241715]
                                    sm:text-4xl
                                "
                            >
                                {deliveryMode ? <T text="Your delivery menu"/> : pickupCheck.features?.contextualStorefrontV2 ? "Find something worth sharing" : "Explore our menu"}
                            </h1>


                            <p
                                className="
                                    mt-3
                                    max-w-xl
                                    text-sm
                                    leading-6
                                    text-[#756763]
                                "
                            >
                                {deliveryMode ? <T text="Choose your favourites for delivery."/> : pickupCheck.features?.contextualStorefrontV2
                                    ? `Browsing ${branch.name}. Prices are shown per piece or per kg. Choose a pickup date to preview availability; we confirm the final quote before payment.`
                                    : dateAware
                                    ? "Choose a pickup date to see what fits, or browse first and decide later."
                                    : "Choose your favourites now. You'll select a convenient pickup time during checkout."}
                            </p>

                        </div>


                        {!pickupCheck.features?.contextualStorefrontV2 && <div
                            className="
                                rounded-2xl
                                border
                                border-[#eadfd6]
                                bg-[#fffaf3]
                                p-3
                                sm:min-w-52
                            "
                        >

                            <p
                                className="
                                    text-[10px]
                                    font-semibold
                                    uppercase
                                    tracking-[0.12em]
                                    text-[#c88a20]
                                "
                            >
                                <T text={deliveryMode ? "Ordering from" : "Pickup branch"} /></p>


                            <p
                                className="
                                    mt-1
                                    truncate
                                    text-sm
                                    font-bold
                                    text-[#241715]
                                "
                            >
                                {branch.name}
                            </p>


                            <Link
                                href="/"
                                className="
                                    mt-2
                                    inline-flex
                                    text-xs
                                    font-semibold
                                    text-[#7a1625]
                                    hover:underline
                                "
                            >
                                <T text="Change branch" /><LinkFeedback /></Link>

                        </div>}

                    </div>}




                    {!pickupCheck.features?.contextualStorefrontV2 && !isLoading
                        &&
                        !error
                        && (
                            <div
                                className="
                                    mt-5
                                    flex
                                    flex-wrap
                                    gap-2
                                    border-t
                                    border-[#eadfd6]
                                    pt-4
                                "
                            >

                                <InfoPill
                                    value={
                                        `${allProducts.length} ${
                                            allProducts.length === 1
                                                ? translate("item")
                                                : "items"
                                        }`
                                    }
                                />

                                <InfoPill
                                    value={
                                        `${categories.length} ${
                                            categories.length === 1
                                                ? "category"
                                                : "categories"
                                        }`
                                    }
                                />

                                <InfoPill
                                    value={deliveryMode ? "Delivery" : "Pickup only"}
                                />

                            </div>
                        )}

                </header>}


                {branchTab === "menu" && mobileFeatures?.branchExperience && (mobileFeatures.futuristicStorefrontV2 || mobileFeatures.checkoutExperienceV2) && <BranchRatingSummary key={branch.id} branchId={branch.id} branchName={branch.name}/>}
                {menuRefreshNotice&&<aside className="menu-refresh-notice" role="status"><T text={menuRefreshNotice}/><button type="button" onClick={retryMenu}><T text="Try again"/></button></aside>}
                {groupedMenu&&!!appearance?.banners.length&&<div className="menu-leading-campaign"><MenuCampaignBanners {...campaignControls} banners={appearance.banners} categories={categories} onSelect={id => {jumpMenuCategory(id);setBrowseCategory({branchId:branch.id,id});}} compact={phoneMenu}/></div>}
                <MenuToolbar enabled={phoneMenu}>
                {!mobileFeatures?.smartAvailability&&(mobileFeatures?.futuristicStorefrontV2||mobileFeatures?.checkoutExperienceV2)&&<button type="button" className="menu-pickup-help menu-standalone-help ordering-tour-replay" aria-label={translate("How to order")} onClick={()=>window.dispatchEvent(new Event(OPEN_ORDERING_TOUR))}><span aria-hidden="true">?</span><T text="How to order"/></button>}
                {deliveryMode && deliveryPreview.complete && deliveryPreview.ids && items.some(item=>!deliveryPreview.ids?.has(item.product.id)) && <div className="menu-delivery-status" role="status">
                    <T text="Some items in your cart are unavailable for this delivery."/>{" "}
                    <Link href="/delivery/check"><T text="Review cart"/></Link>
                </div>}
                {deliveryMode && !deliveryPreview.ids && !deliveryPreview.error && !deliveryPreview.expired && deliveryPreview.hasLocation && <div className="delivery-menu-skeleton" aria-hidden="true">{[1,2,3].map(n=><div key={n}><span/><span/></div>)}</div>}
                {deliveryMode && (deliveryPreview.pending || deliveryPreview.error || deliveryPreview.expired || !deliveryPreview.hasLocation || deliveryPreview.ids?.size === 0) && <div className="menu-delivery-status" role="status">
                    {deliveryPreview.pending ? "Checking what can be delivered…" : deliveryPreview.error ? <>Unable to check delivery. <button type="button" onClick={deliveryPreview.retry}>Retry</button></> : deliveryPreview.expired ? <Link href="/delivery/check?schedule=1">Choose a new delivery time</Link> : !deliveryPreview.hasLocation ? <Link href="/delivery/check?location=1">Choose a delivery address to order</Link> : deliveryPreview.ids?.size === 0 ? <>No items can be delivered at this time. <Link href="/delivery/check?schedule=1">Schedule for later</Link>{" · "}<button type="button" onClick={deliveryPreview.retry}>Check again</button></> : null}
                </div>}
                {dateAware&&mobileFeatures&&<MobileMenuPickup showHelp={!!(mobileFeatures?.futuristicStorefrontV2||mobileFeatures?.checkoutExperienceV2)} compactHeader={phoneMenu} key={branch.id} branchId={branch.id} products={allProducts} today={pickupCheck.today} days={mobileFeatures.futureOrderingDays??30} selection={pickupCheck.intent.selection} date={pickupCheck.intent.date} expired={pickupCheck.intent.expired} selectionUnavailable={pickupCheck.selectionUnavailable} noPickupMessage={pickupCheck.noPickupMessage} availabilityError={pickupCheck.automaticError??pickupCheck.error} onRetry={pickupCheck.retry} automatic={pickupCheck.intent.automatic} onChoosingChange={pickupCheck.setChoosing}/>}

                <div
                    className="gokul-menu-tools
                        mt-5
                        rounded-3xl
                        border
                        border-[#eadfd6]
                        bg-white
                        p-4
                        shadow-sm
                        sm:p-5
                    "
                >

                    <MenuSearch key={branch.id} enhanced={groupedMenu} products={catalogForResults} branchId={branch.id} topOnTap={phoneMenu}
                        orderableIds={menuOrderableIds}
                        onSelectProduct={groupedMenu?goToSearchDish:undefined}
                        premium={groupedMenu}
                        refined={pickupCheck.features?.contextualStorefrontV2 === true}
                        value={
                            search
                        }
                        onChange={value => {
                            if(restoredBrowse?.branchId!==branch.id)searchEditedBranch.current=branch.id;
                            setSearchDestination(null);
                            setSearch(value);
                        }}
                    />


                    {groupedMenu&&!phoneMenu&&<button type="button" className="menu-saved-filter" aria-pressed={savedOnly} onClick={()=>changeMenuSelection({saved:!savedOnly})}><T text="Saved"/></button>}
                    {groupedMenu&&savedOnly&&<SavedDishesHelp/>}
                    {((!isLoading && !error && categories.length > 0)
                        || (phoneMenu && mobileFeatures?.pickupAddOns))
                        && (
                            <div
                                className={phoneMenu ? "mobile-menu-category-entry" : "mt-4"}
                            >

                                {!phoneMenu&&pickupFilter&&<label className="flex min-h-11 items-center gap-2"><input type="checkbox" checked={availableOnly} onChange={event=>setAvailableOnly(event.target.checked)}/><T text="Available at selected pickup time"/></label>}
                                {phoneMenu?<MobileMenuFilters pickupFilter={pickupFilter} mealAction={visibleMeals.length?<MealShortcut onClick={()=>{if(!filterByPickup)clearFilters();requestAnimationFrame(()=>{const target=document.getElementById("menu-meals");const disclosure=target?.closest("details");if(disclosure)disclosure.open=true;target?.scrollIntoView({block:"start",behavior:matchMedia("(prefers-reduced-motion: reduce)").matches?"instant":"smooth"});target?.focus({preventScroll:true});});}}/>:undefined} allSelected={!savedOnly} endAction={<button className="menu-saved-filter" type="button" aria-pressed={savedOnly} onClick={()=>changeMenuSelection({saved:!savedOnly})}><T text="Saved"/></button>} activeId={activeBrowseId} onBrowse={browseMenu} offerAction={!deliveryMode&&mobileFeatures?.pickupAddOns?<MenuOffers key={branch.id} branchId={branch.id}/>:undefined} categories={categories} selected={mobileCategories??(effectiveCategoryId===null?[]:[effectiveCategoryId])} onCategories={ids=>{if(!savedOnly)changeMenuSelection({categoryId:ids.length===1?ids[0]:null});setBrowseCategory(null);setBrowseScroll(null);setMobileCategories(ids);}} maximum={maximumPrice} onMaximum={setMaximumPrice} portions={portionsOnly} onPortions={setPortionsOnly} onResetSearch={()=>{if(search)setSearch("");}}/>:<CategoryTabs
                                    categories={
                                        categories
                                    }
                                    selectedCategoryId={
                                        desktopFamily ? undefined : effectiveCategoryId
                                    }
                                    onSelect={id => {
                                        if (!savedOnly) changeMenuSelection({categoryId:id});
                                        setBrowseCategory(null);
                                        setSelectedCategoryId(id);
                                    }}
                                />}

                            </div>
                        )}

                </div>
                </MenuToolbar>
                {!phoneMenu&&groupedMenu&&appearance&&<BranchMenuAppearance config={{...appearance,banners:[]}} categories={categories} onSelect={id=>jumpMenuCategory(id)}/>}
                {!phoneMenu && !groupedMenu && <BranchMenuAppearance {...campaignControls} config={appearance} categories={categories} onSelect={id=>jumpMenuCategory(id)}/>}



                <div
                    id="gokul-menu-items"
                    className="
                        mt-6
                    "
                >

                    {isLoading
                        && (
                            <ProductSkeletonGrid />
                        )}


                    {!isLoading
                        &&
                        error
                        && (
                            <MenuError
                                message={
                                    error
                                }
                                onRetry={
                                    retryMenu
                                }
                            />
                        )}


                    {groupedMenu&&!deliveryMode&&<MealCollection key={branch.id} branchId={branch.id} products={allProducts}
                        meals={!isLoading&&!error?visibleMeals:[]} shelfHost={filteredProducts.length>0?mealShelfHost:undefined}
                        smartAvailability={mobileFeatures?.smartAvailability===true} pickupItems={deliveryMode ? undefined : pickupCheck.items} stockRevision={pickupCheck.stockRevision}
                        pickupChecking={pickupChecking} pickupSelected={!!pickupCheck.intent.selection}
                        pickupFailed={!!(pickupCheck.error||pickupCheck.automaticError)} onRetryPickup={pickupCheck.retry}/>}

                    {!isLoading
                        &&
                        !error
                        &&
                        categories.length === 0
                        && (
                            <MenuEmptyState
                                title="Menu is not available yet"
                                description={`There are currently no menu items available for ${branch.name}. Please check again shortly or choose another branch.`}
                                actionLabel={translate("Change branch")}
                                actionHref="/"
                            />
                        )}


                    {!isLoading
                        &&
                        !error
                        &&
                        categories.length > 0
                        &&
                        filteredProducts.length > 0
                        && (
                            <>

                                <div
                                    data-filtered={hasActiveFilters} className="menu-result-heading
                                        mb-4
                                        flex
                                        items-end
                                        justify-between
                                        gap-4
                                    "
                                >

                                    <div>

                                        <p
                                            className="
                                                text-xs
                                                font-semibold
                                                uppercase
                                                tracking-[0.12em]
                                                text-[#c88a20]
                                            "
                                        >
                                            {
                                                phoneMenu&&mobileCategories!==null ? mobileCategories.map(id=>categories.find(c=>c.id===id)?.name).filter(Boolean).join(" + ")||translate("All items") : selectedCategory
                                                    ? selectedCategory.name
                                                    : translate(desktopFamily??"All items")
                                            }
                                        </p>


                                        <h2
                                            className="
                                                mt-1
                                                text-xl
                                                font-bold
                                                text-[#241715]
                                            "
                                        >
                                            {
                                                search.trim()
                                                    ? `${filteredProducts.length} ${
                                                        filteredProducts.length === 1
                                                            ? "result"
                                                            : "results"
                                                    }`
                                                    : `${filteredProducts.length} ${
                                                        filteredProducts.length === 1
                                                            ? translate("item")
                                                            : "items"
                                                    } on the menu`
                                            }
                                        </h2>

                                    </div>


                                    {hasActiveFilters
                                        && (
                                            <button
                                                type="button"
                                                onClick={
                                                    clearFilters
                                                }
                                                className="
                                                    shrink-0
                                                    text-sm
                                                    font-semibold
                                                    text-[#7a1625]
                                                    hover:underline
                                                "
                                            >
                                                <T text="Clear filters" /></button>
                                        )}

                                </div>



                                {phoneMenu&&retailBrowse&&<h3 className="menu-retail-collection-title"><T text="Everyday favourites"/></h3>}
                                {pickupCheck.features?.contextualStorefrontV2 ? <div>
                                    {menuSections.map((group,index)=><MenuCategorySection key={phoneMenu?`${group.id}:${activeBrowse?.id??"all"}:${retailBrowse?"retail":"menu"}`:group.id} id={group.id} name={group.name} displayName={phoneMenu&&activeBrowse&&menuFamily(activeBrowse.name)==="Sweets"&&group.id===activeBrowse.id?"Sweets you’ll love":undefined} count={phoneMenu?mobileMenuRows(group.products,portionGroups).length:group.products.length} description={group.description} collapsible={phoneMenu}>{pickupGrid(group.products,groupedMenu&&index===0&&visibleMeals.length>0?<div ref={setMealShelfHost}/>:undefined)}</MenuCategorySection>)}
                                </div> : (
                                <ProductGrid
                                    deliveryBusyId={deliveryBusyId}
                                    pairingSeed={pairingSeed}
                                    pairing={retailBrowse?null:pairing}
                                    portionGroups={groupedMenu?portionGroups:undefined}
                                    catalogProducts={catalogForResults} compactGroups={phoneMenu}
                                    refined={pickupCheck.features?.contextualStorefrontV2 === true}
                                    pickupItems={deliveryMode ? undefined : pickupCheck.items}
                                    pickupChecking={pickupChecking} pickupStatusMessage={pickupStatusMessage}
                                    dateAware={!!dateAware}
                                    products={
                                        filteredProducts
                                    }
                                    ratingSummaries={
                                        ratingSummaries
                                    }
                                    ratingsLoading={
                                        ratingsLoading
                                    }
                                    quantities={
                                        productQuantities
                                    }
                                    weights={
                                        productWeights
                                    }
                                    onIncrease={
                                        guardedIncrease
                                    }
                                    onDecrease={
                                        guardedDecrease
                                    }
                                    onAdd={
                                        handleAddToCart
                                    }
                                />
                                )}

                                {phoneMenu&&retailBrowse&&!search.trim()&&<RetailSweetRail products={deliveryMode?catalogForResults:allProducts} onBrowse={browseMenu}/>}
                            </>
                        )}


                    {!isLoading
                        &&
                        !error
                        &&
                        categories.length > 0
                        &&
                        filteredProducts.length === 0
                        && (!deliveryMode || !!deliveryPreview.ids?.size)
                        && (!filterByPickup || visibleMeals.length === 0)
                        && (
                            <div
                                className="
                                    rounded-3xl
                                    border
                                    border-[#eadfd6]
                                    bg-white
                                    px-6
                                    py-12
                                    text-center
                                "
                            >

                                <div
                                    aria-hidden="true"
                                    className="
                                        mx-auto
                                        flex
                                        h-14
                                        w-14
                                        items-center
                                        justify-center
                                        rounded-full
                                        bg-[#fff4e5]
                                        text-2xl
                                    "
                                >
                                    🔎
                                </div>


                                <h2
                                    className="
                                        mt-4
                                        text-xl
                                        font-bold
                                        text-[#241715]
                                    "
                                >
                                    <T text={filterByPickup&&!pickupFilterReady?"Pickup availability is not ready":"No matching items"} /></h2>


                                <p
                                    className="
                                        mx-auto
                                        mt-2
                                        max-w-md
                                        text-sm
                                        leading-6
                                        text-[#756763]
                                    "
                                >
                                    <T text={filterByPickup ? (pickupFilterReady ? "No items match at this pickup time. Try another time or clear your filters." : "Choose a pickup time or retry the availability check.") : "Try another search or category to see more of the menu."} /></p>


                                <button
                                    type="button"
                                    onClick={
                                        clearFilters
                                    }
                                    className="
                                        mt-5
                                        min-h-11
                                        rounded-xl
                                        border
                                        border-[#eadfd6]
                                        bg-white
                                        px-5
                                        text-sm
                                        font-semibold
                                        text-[#7a1625]
                                        transition

                                        hover:bg-[#fffaf3]
                                        active:scale-[0.98]
                                    "
                                >
                                    <T text="Show all items" /></button>

                            </div>
                        )}

                </div>

                {pickupCheck.features?.contextualStorefrontV2 && !filterByPickup && !isLoading && !error &&
                    <NewBranchItems eligibleIds={deliveryMode?Array.from(deliveryPreview.ids??[]):dateAware?allProducts.filter(p=>pickupAllows(p.id)).map(p=>p.id):undefined} branch={branch} products={deliveryMode?catalogForResults:allProducts} portionGroups={groupedMenu?portionGroups:undefined} onSelect={product => {
                        changeMenuSelection({categoryId:product.categoryId});setSearch("");setBrowseCategory(null);
                        setSelectedCategoryId(product.categoryId);
                        if(phoneMenu){setMobileCategories([product.categoryId]);setMaximumPrice(null);setPortionsOnly(false);}
                        const group=portionGroups.find(g=>g.choices.some(c=>c.productId===product.id));
                        const target=group?.choices.find(c=>catalogForResults.some(p=>p.id===c.productId))?.productId??product.id;
                        requestAnimationFrame(() =>
                            document.getElementById(`gokul-product-${target}`)?.scrollIntoView({behavior: window.matchMedia("(prefers-reduced-motion: reduce)").matches ? "instant" : "smooth", block: "center"}));
                    }} />}

            </section>


            {cartNotice
                && (
                    <div
                        role="status"
                        aria-live="polite"
                        className={`${phoneMenu && cartNotice.success ? "menu-cart-announcement" : ""}
                            fixed
                            bottom-40
                            left-1/2
                            z-70
                            max-w-[calc(100vw-2rem)]
                            -translate-x-1/2
                            rounded-full
                            bg-[#241715]
                            px-4
                            py-2.5
                            text-center
                            text-sm
                            font-semibold
                            text-white
                            shadow-lg
                        `}
                    >
                        <T text={cartNotice.message}/>
                    </div>
                )}


            {(mobileFeatures?.futuristicStorefrontV2===true||mobileFeatures?.checkoutExperienceV2===true)&&mobileFeatures?.contextualStorefrontV2===true&&!error&&categories.length>0&&<FloatingMenuCategories key={branch.id} categories={categories} selectedId={phoneMenu?(mobileCategories?.length===1?mobileCategories[0]:undefined):(effectiveCategoryId??undefined)} allSelected={desktopFamily?false:undefined} hasCart={itemCount>0} onSelect={jumpMenuCategory}/>}
            <FloatingCartButton />


            {weightProduct
                && (
                    <WeightSelectorSheet
                        key={weightProduct.id}
                        product={weightProduct}
                        notice={weightNotice}
                        currentWeightGrams={
                            productWeights[weightProduct.id]
                            ?? null
                        }
                        onClose={() => setWeightProduct(null)}
                        onConfirm={handleWeightConfirm}
                    />
                )}

        </>
        </MenuExperience>
    );
}


function InfoPill({
    value
}: {
    value: string;
}) {
    useTranslation();

    return (
        <span
            className="
                inline-flex
                items-center
                rounded-full
                bg-[#fff4e5]
                px-3
                py-1.5
                text-xs
                font-semibold
                text-[#7a1625]
            "
        >
            {value}
        </span>
    );
}


function MenuError({
    message,
    onRetry
}: {
    message: string;
    onRetry: () => void;
}) {
    useTranslation();

    return (
        <div
            className="
                rounded-3xl
                border
                border-[#eadfd6]
                bg-white
                px-6
                py-12
                text-center
            "
        >

            <div
                aria-hidden="true"
                className="
                    mx-auto
                    flex
                    h-16
                    w-16
                    items-center
                    justify-center
                    rounded-full
                    bg-[#fff4e5]
                    text-3xl
                "
            >
                ⚠
            </div>


            <h2
                className="
                    mt-4
                    text-xl
                    font-bold
                    text-[#241715]
                "
            >
                <T text="Unable to load menu" /></h2>


            <p
                className="
                    mx-auto
                    mt-2
                    max-w-md
                    text-sm
                    leading-6
                    text-[#756763]
                "
            >
                {message}
            </p>


            <button
                type="button"
                onClick={
                    onRetry
                }
                className="
                    mt-5
                    min-h-11
                    rounded-xl
                    bg-[#7a1625]
                    px-5
                    text-sm
                    font-bold
                    text-white!
                    transition

                    hover:bg-[#5d0f1b]
                    active:scale-[0.98]
                "
            >
                <T text="Try again" /></button>

        </div>
    );
}


function MenuEmptyState({
    title,
    description,
    actionLabel,
    actionHref
}: {
    title: string;
    description: string;
    actionLabel: string;
    actionHref: string;
}) {
    useTranslation();

    return (
        <div
            className="
                rounded-3xl
                border
                border-[#eadfd6]
                bg-white
                px-6
                py-12
                text-center
            "
        >

            <div
                aria-hidden="true"
                className="
                    mx-auto
                    flex
                    h-16
                    w-16
                    items-center
                    justify-center
                    rounded-full
                    bg-[#fff4e5]
                    text-3xl
                "
            >
                🍽️
            </div>


            <h2
                className="
                    mt-4
                    text-xl
                    font-bold
                    text-[#241715]
                "
            >
                {title}
            </h2>


            <p
                className="
                    mx-auto
                    mt-2
                    max-w-md
                    text-sm
                    leading-6
                    text-[#756763]
                "
            >
                {description}
            </p>


            <Link
                href={
                    actionHref
                }
                className="
                    mt-5
                    inline-flex
                    min-h-11
                    items-center
                    justify-center
                    rounded-xl
                    bg-[#7a1625]
                    px-5
                    text-sm
                    font-bold
                    text-white!
                    transition

                    hover:bg-[#5d0f1b]
                    active:scale-[0.98]
                "
            >
                {actionLabel}
            <LinkFeedback /></Link>

        </div>
    );
}
