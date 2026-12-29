import {ApiError} from "@/services/apiClient";

/** Retry only advisory delivery reads; reservation/payment mutations never use this helper. */
export async function readDeliveryAvailability<T>(
    read: (signal: AbortSignal) => Promise<T>, signal: AbortSignal, current: () => boolean
): Promise<T> {
    const requireCurrent = () => {
        signal.throwIfAborted();
        if (!current()) throw new DOMException("Delivery selection changed", "AbortError");
    };
    for (let attempt = 0; ; attempt++) {
        requireCurrent();
        const attemptSignal = AbortSignal.any([signal, AbortSignal.timeout(8000)]);
        try {
            const result = await read(attemptSignal);
            attemptSignal.throwIfAborted();
            requireCurrent();
            return result;
        } catch (error) {
            requireCurrent();
            if (attempt >= 2 || !(error instanceof ApiError) || ![429,502,503,504].includes(error.status)) throw error;
            // Never retry ahead of Retry-After. The caller's overall deadline bounds waiting.
            const delay = Math.max(1000, error.retryAfterMs ?? 1500);
            if (delay > 20_000) throw error;
            await new Promise<void>((resolve, reject) => {
                const abort = () => {clearTimeout(timer); signal.removeEventListener("abort", abort); reject(signal.reason);};
                const timer = setTimeout(() => {signal.removeEventListener("abort", abort); resolve();}, delay);
                signal.addEventListener("abort", abort, {once: true});
                if (signal.aborted) abort();
            });
        }
    }
}
