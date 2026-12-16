import Foundation

/// Matches Android's 200-only, no-redirect probe.
enum EnvironmentProbe {
    #if GOKUL_PRODUCTION
    static let origin = URL(string: "https://api.gokulsweets.in")!
    static let catalogue = URL(string: "https://gokulsweets.in/downloads/apps")!
    #else
    static let origin = URL(string: "https://api-dev.gokulsweets.in")!
    static let catalogue = URL(string: "https://dev.gokulsweets.in/downloads/apps")!
    #endif

    static func isAvailable() async -> Bool {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 5
        config.timeoutIntervalForResource = 5
        let session = URLSession(configuration: config, delegate: RejectRedirects(), delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }

        do {
            let (_, response) = try await session.data(from: origin.appendingPathComponent("api/storefront/features"))
            return (response as? HTTPURLResponse)?.statusCode == 200
        } catch {
            return false
        }
    }

    final class RejectRedirects: NSObject, URLSessionTaskDelegate {
        func urlSession(
            _ session: URLSession,
            task: URLSessionTask,
            willPerformHTTPRedirection response: HTTPURLResponse,
            newRequest request: URLRequest,
            completionHandler: @escaping @Sendable (URLRequest?) -> Void
        ) {
            completionHandler(nil)
        }
    }
}
