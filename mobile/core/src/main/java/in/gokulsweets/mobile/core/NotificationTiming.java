package in.gokulsweets.mobile.core;

/** Fail closed for malformed/expired push and never restart its original lifetime on receipt. */
public final class NotificationTiming {
    private NotificationTiming() {}

    public static long remainingMillis(long expiresAtSeconds, long sentAtMillis, int ttlSeconds, long nowMillis) {
        if (expiresAtSeconds <= 0 || expiresAtSeconds > Long.MAX_VALUE / 1000
                || sentAtMillis <= 0 || ttlSeconds <= 0 || nowMillis <= 0) return 0;
        long ttl = ttlSeconds * 1000L;
        if (sentAtMillis > Long.MAX_VALUE - ttl) return 0;
        long deadline = Math.min(expiresAtSeconds * 1000L, sentAtMillis + ttl);
        if (deadline <= nowMillis) return 0;
        return Math.min(ttl, deadline - nowMillis);
    }
}
