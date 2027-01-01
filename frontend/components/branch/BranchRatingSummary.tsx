"use client";

import Link from "next/link";
import {T, useTranslation} from "@/lib/language";
import {useBranchRatingSummary} from "@/hooks/useBranchRatingSummary";

export default function BranchRatingSummary({branchId, branchName}: {branchId: number; branchName: string}) {
    const rating = useBranchRatingSummary(branchId);
    const translate = useTranslation();
    if (!rating) return null;
    return <Link className="customer-branch-rating" href={`/branches/${branchId}#branch-customer-reviews`}
        aria-label={`${branchName}: ${rating.average.toFixed(1)} ${translate("out of 5 from")} ${rating.count} ${translate("ratings")}. ${translate("Read reviews")}`}>
        <span className="customer-branch-rating-score"><span aria-hidden="true">★</span> {rating.average.toFixed(1)}<small>/5</small></span>
        <span className="customer-branch-rating-copy"><T text="Customer reviews"/> <span>({rating.count})</span></span>
        <span className="customer-branch-rating-arrow" aria-hidden="true">›</span>
    </Link>;
}
