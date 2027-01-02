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
