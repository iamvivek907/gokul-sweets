export type PrintJobStatus =
    | "QUEUED"
    | "CLAIMED"
    | "PRINTED"
    | "FAILED"
    | "SUPERSEDED";


export type PrintJobType =
    | "KOT";


export type PrintJobPurpose =
    | "INITIAL_KOT"
    | "REPRINT"
    | "FRESH_PREPARATION";


export type PrinterStation =
    | "KITCHEN"
    | "SWEETS"
    | "BEVERAGE"
    | "FAST_FOOD"
    | "BILLING";


export type ExpiredPrintClaimOutcome = "PRINTED" | "RETRY";


export interface AdminPrintJob {

    id: number;

    branchId: number;

    branchName: string;

    kotId: number;

    kotNumber: string;

    orderNumber: string;
    customerOrderNumber?: number | null;

    printerId: number | null;

    printerName: string | null;

    jobType: PrintJobType;

    purpose: PrintJobPurpose;

    station: PrinterStation;

    status: PrintJobStatus;

    copies: number;

    attemptCount: number;

    maxAttempts: number;

    claimedByAgent: string | null;

    claimedAt: string | null;

    claimExpiresAt: string | null;

    expiredFinalClaim?: boolean;

    queuedAt: string;

    firstAttemptAt: string | null;

    lastAttemptAt: string | null;

    printedAt: string | null;

    failedAt: string | null;

    nextAttemptAt: string | null;

    lastErrorCode: string | null;

    lastErrorMessage: string | null;
}


export interface AdminPrintJobPageResponse {

    jobs: AdminPrintJob[];

    page: number;

    size: number;

    totalElements: number;

    totalPages: number;
}


export interface AdminPrintJobCounts {

    queued: number;

    claimed: number;

    printed: number;

    failed: number;

    permanentlyFailed: number;
}