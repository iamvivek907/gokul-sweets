import Foundation
import Security

/// Stores one approved credential in this app's private, device-only Keychain.
enum DeviceAccess {
    private static let query: [String: Any] = [
        kSecClass as String: kSecClassGenericPassword,
        kSecAttrService as String: Bundle.main.bundleIdentifier ?? "in.gokulsweets.dev",
        kSecAttrAccount as String: "approved-mobile-device"
    ]

    static func read() -> String {
        var lookup = query
        lookup[kSecReturnData as String] = true
        lookup[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(lookup as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data else { return "" }
        return String(data: data, encoding: .utf8) ?? ""
    }

    static func save(_ token: String) {
        clear()
        var entry = query
        entry[kSecValueData as String] = Data(token.utf8)
        entry[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(entry as CFDictionary, nil)
    }

    static func installationId() throws -> String {
        var item = query
        item[kSecAttrAccount as String] = "mobile-installation-id"
        var lookup = item
        lookup[kSecReturnData as String] = true
        lookup[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        let status = SecItemCopyMatching(lookup as CFDictionary, &result)
        if status == errSecSuccess, let data = result as? Data,
           let identifier = String(data: data, encoding: .utf8) {
            return identifier
        }
        guard status == errSecItemNotFound else { throw URLError(.cannotCreateFile) }
        let identifier = UUID().uuidString.lowercased()
        item[kSecValueData as String] = Data(identifier.utf8)
        item[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        let saved = SecItemAdd(item as CFDictionary, nil)
        if saved == errSecDuplicateItem { return try installationId() }
        guard saved == errSecSuccess else { throw URLError(.cannotCreateFile) }
        return identifier
    }

    static func clear() {
        SecItemDelete(query as CFDictionary)
    }
}

/// Same-origin, uncached mobile API with redirects disabled.
enum DeviceAPI {
    struct Failure: Error {
        let status: Int
    }

    struct Compatibility: Decodable {
        let recommendedBuild: Int
    }

    /// Uses the password shown at device approval. Browser credentials stay in the web portal.
    static func signIn(role: String, username: String, password: String) async throws -> String {
        struct Login: Decodable { let token: String }
        let data = try await request(role + "/login", method: "POST", body: [
            "username": username.trimmingCharacters(in: .whitespacesAndNewlines),
            "password": password.trimmingCharacters(in: .whitespacesAndNewlines),
            "installation": try DeviceAccess.installationId()
        ])
        let token = try JSONDecoder().decode(Login.self, from: data).token
        guard token.range(of: "^[A-Za-z0-9_-]{43}$", options: .regularExpression) != nil else {
            throw URLError(.cannotParseResponse)
        }
        return token
    }

    static func updateAvailable() async -> Bool {
        let build = Int(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "") ?? 1
        guard let data = try? await request("compatibility"),
              let compatibility = try? JSONDecoder().decode(Compatibility.self, from: data) else { return false }
        return compatibility.recommendedBuild > build
    }

    static func request(
        _ path: String,
        method: String = "GET",
        token: String? = nil,
        body: [String: String]? = nil,
        recoveryOnly: Bool = false,
        orderNumbers: [String]? = nil,
        key: UUID? = nil,
        query: [URLQueryItem] = []
    ) async throws -> Data {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = path.contains("/otp/") ? 20 : 5
        config.timeoutIntervalForResource = path.contains("/otp/") ? 25 : 10
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        let session = URLSession(configuration: config, delegate: EnvironmentProbe.RejectRedirects(), delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }
        let endpoint = EnvironmentProbe.origin.appendingPathComponent("api/mobile/v1/" + path)
        guard var components = URLComponents(url: endpoint, resolvingAgainstBaseURL: false) else {
            throw URLError(.badURL)
        }
        if !query.isEmpty { components.queryItems = query }
        guard let url = components.url else { throw URLError(.badURL) }
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        if let key { request.setValue(key.uuidString, forHTTPHeaderField: "Idempotency-Key") }
        if let body {
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            if orderNumbers != nil || recoveryOnly {
                var payload: [String: Any] = body
                if let orderNumbers { payload["orderNumbers"] = orderNumbers }
                if recoveryOnly { payload["recoveryOnly"] = true }
                request.httpBody = try JSONSerialization.data(withJSONObject: payload)
            } else {
                request.httpBody = try JSONEncoder().encode(body)
            }
        }
        let (data, response) = try await session.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard (200..<300).contains(status) else { throw Failure(status: status) }
        guard data.count <= 128 * 1024 else { throw URLError(.dataLengthExceedsMaximum) }
        return data
    }
}
