import {ApiError} from "@/services/apiClient";

type RetryOptions = {
    maxRetries?: number;
    attemptTimeoutMs?: number;
    maxWaitMs?: number;
    /** Keep a server cooldown across repeated menu sweeps, including manual refresh. */
    cooldown?: {notBeforeMs: number};
};

/** Retry only advisory delivery reads; reservation/payment mutations never use this helper. */
export async function readDeliveryAvailability<T>(
    read: (signal: AbortSignal) => Promise<T>, signal: AbortSignal, current: () => boolean, options: RetryOptions = {}
): Promise<T> {
    const {maxRetries = 2, attemptTimeoutMs = 8000, maxWaitMs = 20_000, cooldown} = options;
    const requireCurrent = () => {
        signal.throwIfAborted();
        if (!current()) throw new DOMException("Delivery selection changed", "AbortError");
    };
    const wait = async (delay: number) => {
        if (delay <= 0) return;
        await new Promise<void>((resolve, reject) => {
            const abort = () => {clearTimeout(timer); signal.removeEventListener("abort", abort); reject(signal.reason);};
            const timer = setTimeout(() => {signal.removeEventListener("abort", abort); resolve();}, delay);
            signal.addEventListener("abort", abort, {once: true});
            if (signal.aborted) abort();
        });
        requireCurrent();
    };
    requireCurrent();
    const outstanding = (cooldown?.notBeforeMs ?? 0) - Date.now();
    if (outstanding > maxWaitMs) throw new Error("Delivery capacity is rate limited. Try again later.");
    await wait(outstanding);
    for (let attempt = 0; ; attempt++) {
        requireCurrent();
        const attemptSignal = AbortSignal.any([signal, AbortSignal.timeout(attemptTimeoutMs)]);
        try {
            const result = await read(attemptSignal);
            attemptSignal.throwIfAborted();
            requireCurrent();
            return result;
        } catch (error) {
            requireCurrent();
            const retryableApiError = error instanceof ApiError && (
                [429,502,503,504].includes(error.status) || (error.status === 0 && error.code === "CONNECTION_FAILED")
            );
            const attemptTimedOut = attemptSignal.aborted && attemptSignal.reason?.name === "TimeoutError";
            if (!retryableApiError && !attemptTimedOut) throw error;
            const delay = Math.max(1000, (error instanceof ApiError ? error.retryAfterMs : null) ?? 1500);
            if (cooldown) cooldown.notBeforeMs = Math.max(cooldown.notBeforeMs, Date.now() + delay);
            // Never retry ahead of Retry-After. The caller's overall deadline bounds waiting.
            if (attempt >= maxRetries || delay > maxWaitMs) throw error;
            await wait(delay);
        }
    }
}
