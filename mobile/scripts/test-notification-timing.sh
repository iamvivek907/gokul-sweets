#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cat > "$work/NotificationTimingTest.java" <<'JAVA'
import in.gokulsweets.mobile.core.NotificationTiming;
public class NotificationTimingTest {
    private static void check(long expected, long actual) {
        if (actual != expected) throw new AssertionError(expected + " != " + actual);
    }
    public static void main(String[] args) {
        long resolved = NotificationTiming.resolvedUntil(100_000);
        check(220_000, resolved);
        if (!NotificationTiming.isResolved(resolved, 100_001)
                || NotificationTiming.isResolved(resolved, 220_000)
                || NotificationTiming.isResolved(0, 100_000)) throw new AssertionError("resolved alert lifetime");
        check(0, NotificationTiming.resolvedUntil(Long.MAX_VALUE));
        check(5000, NotificationTiming.remainingMillis(120, 100000, 20, 115000));
        check(0, NotificationTiming.remainingMillis(120, 100000, 20, 120000));
        check(2000, NotificationTiming.remainingMillis(150, 100000, 10, 108000));
        check(0, NotificationTiming.remainingMillis(150, 100000, 10, 111000));
        check(0, NotificationTiming.remainingMillis(Long.MAX_VALUE, 100000, 20, 100000));
        check(0, NotificationTiming.remainingMillis(120, 100000, 0, 100000));
    }
}
JAVA
javac -d "$work" "$root/core/src/main/java/in/gokulsweets/mobile/core/NotificationTiming.java" "$work/NotificationTimingTest.java"
java -cp "$work" NotificationTimingTest
cat > "$work/PhoneOtpRecoveryTest.java" <<'JAVA'
import in.gokulsweets.mobile.core.PhoneOtpRecovery;
import static in.gokulsweets.mobile.core.PhoneOtpRecovery.Mode.*;
public class PhoneOtpRecoveryTest {
    private static void check(PhoneOtpRecovery.Mode expected, PhoneOtpRecovery.Mode actual) {
        if (expected != actual) throw new AssertionError(expected + " != " + actual);
    }
    public static void main(String[] args) {
        long expiry = 300_000;
        long receipt = PhoneOtpRecovery.recoveryUntil(299_000);
        check(VERIFY, PhoneOtpRecovery.mode(true, 299_000, expiry, 0, false));
        check(EXPIRED, PhoneOtpRecovery.mode(true, expiry, expiry, 0, false));
        check(RECEIPT, PhoneOtpRecovery.mode(true, 299_500, expiry, receipt, true));
        check(RECEIPT, PhoneOtpRecovery.mode(true, expiry, expiry, receipt, false));
        check(RECEIPT, PhoneOtpRecovery.mode(true, receipt - 1, expiry, receipt, false));
        check(EXPIRED, PhoneOtpRecovery.mode(true, receipt, expiry, receipt, true));
        check(START, PhoneOtpRecovery.mode(false, expiry, expiry, receipt, true));
    }
}
JAVA
javac -d "$work" "$root/core/src/main/java/in/gokulsweets/mobile/core/PhoneOtpRecovery.java" "$work/PhoneOtpRecoveryTest.java"
java -cp "$work" PhoneOtpRecoveryTest
