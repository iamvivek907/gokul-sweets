/** The entry appears at each opening of the home route; a choice advances only this mounted visit. */
export function shouldShowIntentGateway(enabled: boolean, enteredThisOpening: boolean): boolean {
    return enabled && !enteredThisOpening;
}

/** Use a single ordering home when the storefront is enabled without the editorial entrance. */
export function usesDirectOrderingHome(features?: {
    customerHomeV2?: boolean;
    preHomeIntentGateway?: boolean;
} | null): boolean {
    return features?.customerHomeV2 === true && features.preHomeIntentGateway === false;
}

/** Ordinary navigation returns to the ordering home. Explicit branch details remain deep-linkable. */
export function customerHomeDestination(features?: {
    customerHomeV2?: boolean;
    preHomeIntentGateway?: boolean;
    branchExperience?: boolean;
} | null, branchId?: number) {
    if (usesDirectOrderingHome(features) || !features?.branchExperience) return {href: "/", label: "Home"};
    return branchId !== undefined
        ? {href: `/branches/${branchId}`, label: "Branch home"}
        : {href: "/branches", label: "All branches"};
}
