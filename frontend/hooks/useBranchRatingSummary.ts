"use client";

import {useEffect, useState} from "react";
import {apiClient} from "@/services/apiClient";

export type BranchRatingSummary = {average: number; count: number};

/** Only display a real, published aggregate. Unknown or empty data is not a rating. */
export function publishedBranchRating(data: unknown): BranchRatingSummary | null {
    if (!data || typeof data !== "object" || !("overallExperience" in data)) return null;
    const value = data.overallExperience;
    if (!value || typeof value !== "object" || !("average" in value) || !("count" in value)) return null;
    const {average, count} = value;
    if (typeof average !== "number" || !Number.isFinite(average) || average < 1 || average > 5 ||
        typeof count !== "number" || !Number.isSafeInteger(count) || count < 1) return null;
    return {average, count};
}

export function useBranchRatingSummary(branchId: number) {
    const [result, setResult] = useState<{branchId: number; rating: BranchRatingSummary | null} | null>(null);
    useEffect(() => {
        const controller = new AbortController();
        const timeout = setTimeout(() => controller.abort(), 8000);
        apiClient<unknown>(`/api/branches/${branchId}/discovery`, {signal: controller.signal})
            .then(data => {
                if (!controller.signal.aborted) setResult({branchId, rating: publishedBranchRating(data)});
            })
            .catch(() => {
                if (!controller.signal.aborted) setResult({branchId, rating: null});
            })
            .finally(() => clearTimeout(timeout));
        return () => {
            clearTimeout(timeout);
            controller.abort();
        };
    }, [branchId]);
    return result?.branchId === branchId ? result.rating : null;
}
