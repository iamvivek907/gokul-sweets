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
