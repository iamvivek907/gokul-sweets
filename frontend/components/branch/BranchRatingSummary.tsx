"use client";

import {useState} from "react";
import {T, useTranslation} from "@/lib/language";
import {useBranchRatingSummary} from "@/hooks/useBranchRatingSummary";
import MenuDiscoverySheet from "@/components/menu/MenuDiscoverySheet";
import BranchReviewList from "./BranchReviewList";

export default function BranchRatingSummary({branchId, branchName}: {branchId: number; branchName: string}) {
    const rating = useBranchRatingSummary(branchId);
    const translate = useTranslation();
    const [open, setOpen] = useState(false);
    const [stars, setStars] = useState<number|null>(null);
    if (!rating) return null;
    return <>
        <button type="button" className="customer-branch-rating" aria-haspopup="dialog"
            onClick={()=>{setStars(null);setOpen(true);}}
            aria-label={`${branchName}: ${rating.average.toFixed(1)} ${translate("out of 5 from")} ${rating.count} ${translate("ratings")}. ${translate("Read reviews")}`}>
            <span className="customer-branch-rating-score"><span aria-hidden="true">★</span> {rating.average.toFixed(1)}<small>/5</small></span>
            <span className="customer-branch-rating-copy"><T text="Customer reviews"/> <span>({rating.count})</span></span>
            <span className="customer-branch-rating-arrow" aria-hidden="true">›</span>
        </button>
        {open && <MenuDiscoverySheet title={translate("Customer reviews")} className="customer-reviews-sheet"
            onClose={()=>setOpen(false)} inlineModal stableMenuLayer tactile immediateDismiss>
            <div className="customer-reviews-summary">
                <span className="customer-reviews-score"><span aria-hidden="true">★</span> {rating.average.toFixed(1)}<small>/5</small></span>
                <div><strong>{branchName}</strong><p>{rating.count} <T text="published reviews"/></p></div>
            </div>
            <div className="customer-reviews-filters" aria-label={translate("Filter reviews")}>
                {[null,5,4,3,2,1].map(value=><button type="button" key={value??"all"} aria-pressed={stars===value}
                    onClick={()=>setStars(value)}>{value===null?<T text="All"/>:<>{value} ★</>}</button>)}
            </div>
            <BranchReviewList key={`${branchId}:${stars}`} branchId={branchId} stars={stars} compact onClear={()=>setStars(null)}/>
        </MenuDiscoverySheet>}
    </>;
}
