import Foundation

/// Persist a short tombstone for a resolved offer/order so delayed push cannot re-alert after a restart.
struct ResolvedAlerts {
    private let key: String
    private let defaults: UserDefaults
    init(key: String, defaults: UserDefaults = .standard) {
        self.key = key
        self.defaults = defaults
    }

    func record(_ ids: [String], now: Date = Date()) -> Set<String> {
        var entries = defaults.dictionary(forKey: key)?.compactMapValues { ($0 as? NSNumber)?.doubleValue } ?? [:]
        let time = now.timeIntervalSince1970
        entries = entries.filter { $0.value > time }
        let valid = Set(ids.compactMap { UUID(uuidString: $0)?.uuidString.lowercased() })
        for id in valid { entries[id] = time + 120 }
        defaults.set(entries, forKey: key)
        return valid
    }

    func contains(_ id: String, now: Date = Date()) -> Bool {
        guard let normalized = UUID(uuidString: id)?.uuidString.lowercased(),
              let until = (defaults.dictionary(forKey: key)?[normalized] as? NSNumber)?.doubleValue else { return false }
        return until > now.timeIntervalSince1970
    }
}
