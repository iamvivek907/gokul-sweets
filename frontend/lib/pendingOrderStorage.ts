import type {
    PendingOrderSession
} from "@/types/pendingOrder";


const PENDING_ORDER_STORAGE_KEY =
    "gokul-pending-order";

const PENDING_ORDER_CHANGE_EVENT =
    "gokul-pending-order-change";


export function getPendingOrderSnapshot():
    string {

    if (
        typeof window === "undefined"
    ) {

        return "";
    }


    const raw=window.localStorage.getItem(PENDING_ORDER_STORAGE_KEY)??"";
    try {const generation=JSON.parse(raw)?.identityGeneration;if(generation!==undefined&&generation!==(window.localStorage.getItem("gokul-customer-identity-revision")??""))return "";}catch{/* Preserve legacy raw marker semantics. */}
    return raw;
}


export function getServerPendingOrderSnapshot():
    string {

    return "";
}


export function subscribeToPendingOrder(
    callback: () => void
): () => void {

    if (
        typeof window === "undefined"
    ) {

        return () => {};
    }


    const handleStorage =
        (
            event: StorageEvent
        ) => {

            if (
                (event.key ===
                PENDING_ORDER_STORAGE_KEY || event.key==="gokul-customer-identity-revision")
            ) {

                callback();
            }
        };


    const handleLocalChange =
        () => {

            callback();
        };


    window.addEventListener(
        "storage",
        handleStorage
    );


    window.addEventListener(
        PENDING_ORDER_CHANGE_EVENT,
        handleLocalChange
    );
    window.addEventListener("gokul-customer-identity-changed",handleLocalChange);


    return () => {

        window.removeEventListener(
            "storage",
            handleStorage
        );


        window.removeEventListener(
            PENDING_ORDER_CHANGE_EVENT,
            handleLocalChange
        );
        window.removeEventListener("gokul-customer-identity-changed",handleLocalChange);
    };
}


export function parsePendingOrder(
    value: string
): PendingOrderSession | null {

    if (!value) {
        return null;
    }


    try {

        const parsed =
            JSON.parse(
                value
            ) as Partial<PendingOrderSession> & {identityGeneration?:string};
        if(typeof window!=="undefined" && parsed.identityGeneration!==undefined && parsed.identityGeneration!==(window.localStorage.getItem("gokul-customer-identity-revision")??""))return null;


        if (
            typeof parsed.orderId !== "number"
            ||
            typeof parsed.orderNumber !== "string"
            ||
            typeof parsed.orderStatus !== "string"
            ||
            typeof parsed.branchId !== "number"
            ||
            (typeof parsed.pickupSlotId !== "number" &&
                !(parsed.fulfillmentType === "DELIVERY" && parsed.pickupSlotId === null))
            ||
            typeof parsed.totalAmount !== "number"
            ||
            typeof parsed.reservationExpiresAt !== "string"
            ||
            typeof parsed.createdAt !== "string"
            ||
            typeof parsed.cartFingerprint !== "string"
        ) {

            return null;
        }


        return {
            orderId:
                parsed.orderId,

            orderNumber:
                parsed.orderNumber,

            orderStatus:
                parsed.orderStatus,

            branchId:
                parsed.branchId,

            pickupSlotId:
                parsed.pickupSlotId,
            fulfillmentType: parsed.fulfillmentType === "DELIVERY" ? "DELIVERY" : "PICKUP",

            totalAmount:
                parsed.totalAmount,
            ...(parsed.offerRecheckRequired===true?{offerRecheckRequired:true}:{}),
            ...(parsed.priceReviewRequired===true?{priceReviewRequired:true}:{}),

            reservationExpiresAt:
                parsed.reservationExpiresAt,

            createdAt:
                parsed.createdAt,

            cartFingerprint:
                parsed.cartFingerprint
        };

    } catch {

        return null;
    }
}


export function savePendingOrder(
    order: PendingOrderSession
): void {

    if (
        typeof window === "undefined"
    ) {

        return;
    }


    window.localStorage.setItem(
        PENDING_ORDER_STORAGE_KEY,
        JSON.stringify({...order, identityGeneration:window.localStorage.getItem("gokul-customer-identity-revision")??""})
    );


    window.dispatchEvent(
        new Event(
            PENDING_ORDER_CHANGE_EVENT
        )
    );
}


export function clearPendingOrder():
    void {

    if (
        typeof window === "undefined"
    ) {

        return;
    }


    window.localStorage.removeItem(
        PENDING_ORDER_STORAGE_KEY
    );


    window.dispatchEvent(
        new Event(
            PENDING_ORDER_CHANGE_EVENT
        )
    );
}
