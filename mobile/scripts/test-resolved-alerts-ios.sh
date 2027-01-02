#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
cat > "$work/main.swift" <<'SWIFT'
import Foundation
let suite = "gokul-resolved-alerts-test-" + UUID().uuidString
let defaults = UserDefaults(suiteName: suite)!
defer { defaults.removePersistentDomain(forName: suite) }
let id = UUID().uuidString
let another = UUID().uuidString
let now = Date(timeIntervalSince1970: 10000)
let alerts = ResolvedAlerts(key: "rider", defaults: defaults)
precondition(!alerts.contains(id, now: now))
precondition(alerts.record([id, "invalid"], now: now) == Set([id.lowercased()]))
let restarted = ResolvedAlerts(key: "rider", defaults: defaults)
precondition(restarted.contains(id.lowercased(), now: now.addingTimeInterval(30)))
precondition(!restarted.contains(another, now: now.addingTimeInterval(30)))
precondition(!ResolvedAlerts(key: "staff", defaults: defaults).contains(id, now: now))
precondition(!restarted.contains(id, now: now.addingTimeInterval(120)))
_ = restarted.record([], now: now.addingTimeInterval(120))
precondition(defaults.dictionary(forKey: "rider")?.isEmpty == true)
SWIFT
swiftc "$root/ios/Shared/ResolvedAlerts.swift" "$work/main.swift" -o "$work/test"
"$work/test"
cat > "$work/main.swift" <<'SWIFT'
import Foundation
let otpExpiry = Date(timeIntervalSince1970: 300)
let sent = Date(timeIntervalSince1970: 299)
let receipt = PhoneOtpRecovery.recoveryUntil(sent)
func mode(_ now: Date, _ until: Date, _ prefer: Bool, _ hasChallenge: Bool = true) -> PhoneOtpRecovery.Mode {
    PhoneOtpRecovery.mode(hasChallenge: hasChallenge, now: now, otpUntil: otpExpiry,
                          receiptUntil: until, preferReceipt: prefer)
}
precondition(mode(sent, .distantPast, false) == .verify)
precondition(mode(otpExpiry, .distantPast, false) == .expired)
precondition(mode(sent, receipt, true) == .receipt)
precondition(mode(otpExpiry, receipt, false) == .receipt)
precondition(mode(receipt.addingTimeInterval(-1), receipt, false) == .receipt)
precondition(mode(receipt, receipt, true) == .expired)
precondition(mode(otpExpiry, receipt, true, false) == .start)
SWIFT
swiftc "$root/ios/Shared/PhoneOtpRecovery.swift" "$work/main.swift" -o "$work/recovery-test"
"$work/recovery-test"
