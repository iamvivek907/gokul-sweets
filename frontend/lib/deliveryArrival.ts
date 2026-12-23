export type ArrivalWindow = {id: number; serviceDate: string; startsAt: string; endsAt: string};
export type ArrivalPreference = {date: string; time: string; branchId: number};

/** Select a capacity-backed arrival; never silently move a scheduled preference. */
export function chooseDeliveryWindow<T extends ArrivalWindow>(windows: T[], preference?: ArrivalPreference): T | undefined {
    return [...windows].sort((a,b) => a.serviceDate.localeCompare(b.serviceDate)
        || a.startsAt.localeCompare(b.startsAt) || a.id-b.id).find(window => !preference ||
        (window.serviceDate === preference.date && window.startsAt.slice(0,5) <= preference.time
            && preference.time < window.endsAt.slice(0,5)));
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
    return day + " · " + time(window.startsAt) + "–" + time(window.endsAt);
}
