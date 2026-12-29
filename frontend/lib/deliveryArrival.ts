export type ArrivalWindow = {id: number; serviceDate: string; startsAt: string; endsAt: string; earliestArrivalAt?: string | null; paymentDeadline?: string | null};
export type ArrivalPreference = {date: string; time: string; branchId: number};

function earliestArrivalTime(window: ArrivalWindow) {
    // The backend uses local IST business timestamps, not browser-local time.
    return window.earliestArrivalAt?.slice(11) ?? window.startsAt;
}

/** Select a capacity-backed arrival; never silently move a scheduled preference. */
export function chooseDeliveryWindow<T extends ArrivalWindow>(windows: T[], preference?: ArrivalPreference): T | undefined {
    return [...windows].sort((a,b) => a.serviceDate.localeCompare(b.serviceDate)
        || earliestArrivalTime(a).localeCompare(earliestArrivalTime(b)) || a.id-b.id).find(window => !preference ||
        (window.serviceDate === preference.date && window.startsAt.slice(0,5) <= preference.time
            && preference.time < window.endsAt.slice(0,5)
            && new Date(preference.date + "T" + preference.time + ":00+05:30").getTime()
                >= new Date(window.serviceDate + "T" + earliestArrivalTime(window) + (earliestArrivalTime(window).length === 5 ? ":00" : "") + "+05:30").getTime()));;
}

/** Future ordering for pickup is independent of planned delivery. */
export function deliverySchedulingDays(features: {futureOrderingDays: number; plannedDeliveryProduction?: boolean}) {
    return features.plannedDeliveryProduction === false ? 0 : Math.max(0, Math.min(features.futureOrderingDays, 30));
}

export function arrivalPreferenceIsFuture(preference: ArrivalPreference, now = new Date()) {
    return new Date(preference.date + "T" + preference.time + ":00+05:30").getTime() > now.getTime();
}

/** An IST arrival range from server-provided capacity, not a client-invented promise. */
export function formatArrivalWindow(window: ArrivalWindow) {
    const date = new Date(window.serviceDate + "T12:00:00+05:30");
    const day = new Intl.DateTimeFormat("en-IN",{timeZone:"Asia/Kolkata",day:"numeric",month:"short"}).format(date);
    const time = (value: string) => new Intl.DateTimeFormat("en-IN",{timeZone:"Asia/Kolkata",hour:"numeric",minute:"2-digit",hour12:true})
        .format(new Date(window.serviceDate + "T" + value.slice(0,5) + ":00+05:30"));
    const earliest = new Date(window.serviceDate + "T" + earliestArrivalTime(window) + (earliestArrivalTime(window).length === 5 ? ":00" : "") + "+05:30");
    const end = new Date(window.serviceDate + "T" + window.endsAt.slice(0,5) + ":00+05:30");
    const rounded = new Date(Math.min(end.getTime(), Math.ceil(earliest.getTime() / 60_000) * 60_000));
    const label = new Intl.DateTimeFormat("en-IN",{timeZone:"Asia/Kolkata",hour:"numeric",minute:"2-digit",hour12:true}).format(rounded);
    return day + " · " + (rounded.getTime() === end.getTime() ? "By " + time(window.endsAt) : label + "–" + time(window.endsAt));
}

/** Suggest a future time without promising capacity. Round to the next half hour in IST. */
export function suggestedDeliveryTime(date: string, now = new Date()): string {
    const parts = new Intl.DateTimeFormat("en-GB", {
        timeZone: "Asia/Kolkata", year:"numeric", month:"2-digit", day:"2-digit",
        hour:"2-digit", minute:"2-digit", hourCycle:"h23"
    }).formatToParts(now);
    const get = (type: string) => parts.find(part => part.type === type)?.value;
    const today = get("year")+"-"+get("month")+"-"+get("day");
    if (date > today) return "12:00";
    if (date !== today) return "";
    const minutes = Math.max(12*60, (Math.floor((Number(get("hour"))*60+Number(get("minute")))/30)+1)*30);
    return minutes >= 1440 ? "" : String(Math.floor(minutes/60)).padStart(2,"0")+":"+String(minutes%60).padStart(2,"0");
}

/** A revalidated estimate replaces the provisional one; an expired promise is never displayed. */
export function displayedDeliveryArrival<T extends ArrivalWindow>(window: T | undefined, confirmed: (Omit<ArrivalWindow, "id" | "paymentDeadline"> & {windowId: number; expiresAt: string}) | null | undefined, usable: boolean): T | undefined {
    if (!usable || !window) return undefined;
    if (!confirmed) return window;
    if (confirmed.windowId !== window.id) return undefined;
    // The signed price is not permission to start payment beyond the earlier
    // capacity cutoff (including during a rolling backend deployment).
    const expiry = deliveryWindowDeadline({...confirmed, id: window.id, paymentDeadline: confirmed.expiresAt});
    const capacityDeadline = window.paymentDeadline ? deliveryWindowDeadline(window) : Infinity;
    const cutoff = Math.min(expiry, capacityDeadline);
    return {...window, serviceDate: confirmed.serviceDate, startsAt: confirmed.startsAt,
        endsAt: confirmed.endsAt, earliestArrivalAt: confirmed.earliestArrivalAt,
        paymentDeadline: capacityDeadline < expiry ? new Date(cutoff).toISOString() : confirmed.expiresAt};
}

export function deliveryRecoveryRequired(expired: boolean, hasQuote: boolean, hasSelectedWindow: boolean) {
    return expired || (hasQuote && !hasSelectedWindow);
}


/** The end of a delivery window is a local IST timestamp, independent of device timezone. */
export function deliveryWindowDeadline(window: ArrivalWindow): number {
    const end = Date.parse(window.serviceDate + "T" + window.endsAt + (window.endsAt.length === 5 ? ":00" : "") + "+05:30");
    if (!window.paymentDeadline) return end; // Older backend during rolling deployment.
    const deadline = Date.parse(window.paymentDeadline + (/Z$|[+-]\d{2}:\d{2}$/.test(window.paymentDeadline) ? "" : "+05:30"));
    return Number.isFinite(deadline) ? Math.min(end, deadline) : 0;
}

export function deliveryWindowIsFuture(window: ArrivalWindow, now = Date.now()): boolean {
    return deliveryWindowDeadline(window) > now;
}

export type DeliveryPriceStatus = "AVAILABLE" | "MINIMUM_NOT_MET" | "CART_CHANGED" | "DELIVERY_UNAVAILABLE";

/** A missing status is supported for older backends; explicit rejections always block checkout. */
export function deliveryPriceRejection(status?: DeliveryPriceStatus | null, minimum?: number): string {
    switch (status) {
        case "MINIMUM_NOT_MET": return minimum != null && minimum > 0
            ? "Add items to reach the ₹" + minimum + " minimum order for this address."
            : "Add more items to meet the delivery minimum order.";
        case "CART_CHANGED": return "Some items or prices have changed. Review your cart and check delivery again.";
        case "DELIVERY_UNAVAILABLE": return "Delivery is unavailable for this cart right now. Try again or switch to pickup.";
        default: return "";
    }
}

/** A changed address invalidates reservations, not the customer's requested arrival. */
export function rebindDeliveryPreference(previous: {owner: string | undefined; arrivalPreference?: ArrivalPreference} | undefined, owner: string | undefined, branchId: number | undefined): ArrivalPreference | undefined {
    return previous?.owner === owner && previous?.arrivalPreference && branchId
        ? {...previous.arrivalPreference, branchId} : undefined;
}


/** A response may arrive after its last permissible payment initiation time. */
export function chooseLiveDeliveryWindow<T extends ArrivalWindow>(quote: {provisionalWindows: T[]; paymentDeadlines?: Record<string,string>}, preference?: ArrivalPreference, now = Date.now()): T | undefined {
    return chooseDeliveryWindow(quote.provisionalWindows.filter(window =>
        deliveryWindowIsFuture({...window, paymentDeadline: quote.paymentDeadlines?.[String(window.id)] ?? window.paymentDeadline}, now)), preference);
}
