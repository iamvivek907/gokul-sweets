import SwiftUI

/// Read-only acceptance queue for the branch assigned to a DEV staff credential.
@MainActor
struct StaffQueueView: View {
    @Environment(\.scenePhase) private var scenePhase
    @State private var credential = ""
    @State private var queue: StaffQueue?
    private static let credentialPrompt = "Enter a credential issued from the staff portal."
    @State private var status = StaffQueueView.credentialPrompt
    @State private var request: Task<Void, Never>?

    var body: some View {
        NavigationStack {
            if scenePhase == .active {
                List {
                    Section("Device access") {
                        SecureField(
                            "Staff device credential",
                            text: Binding(get: { credential }, set: updateCredential)
                        )
                            .textInputAutocapitalization(.never)
                            .autocorrectionDisabled()
                        Button("Load branch queue", action: loadQueue)
                            .disabled(request != nil)
                        Text(status)
                            .foregroundStyle(.secondary)
                            .accessibilityIdentifier("staff.queue.status")
                    }
                    if let queue, !queue.orders.isEmpty {
                        Section("Branch \(queue.branchId)") {
                            ForEach(queue.orders) { order in
                                VStack(alignment: .leading, spacing: 5) {
                                    Text(order.orderNumber).font(.headline)
                                    Text(order.state.capitalized)
                                    if let deadline = order.responseDeadline {
                                        Text("Response deadline \(deadline)")
                                    }
                                    if let handler = order.handler {
                                        Text("Handled by \(handler)")
                                    }
                                }
                                .padding(.vertical, 4)
                            }
                        }
                    }
                }
                .navigationTitle("Paid order queue")
            } else {
                Text("Staff queue").accessibilityAddTraits(.isHeader)
            }
        }
        .onChange(of: scenePhase) { phase in
            if phase == .background {
                resetQueue()
                credential = ""
            }
        }
    }

    private func updateCredential(_ value: String) {
        guard value != credential else { return }
        resetQueue()
        credential = value
    }

    private func resetQueue() {
        request?.cancel()
        request = nil
        queue = nil
        status = Self.credentialPrompt
    }

    private func loadQueue() {
        resetQueue()
        let enteredCredential = credential
        let token = enteredCredential.trimmingCharacters(in: .whitespacesAndNewlines)
        guard token.range(of: "^[A-Za-z0-9_-]{43}$", options: .regularExpression) != nil else {
            status = "Enter a valid staff device credential."
            return
        }
        status = "Checking your assigned branch…"
        request = Task {
            do {
                let result = try await StaffQueue.load(token: token)
                guard !Task.isCancelled, credential == enteredCredential else { return }
                queue = result
                status = result.orders.isEmpty
                    ? "No paid orders in the queue for branch \(result.branchId)."
                    : "\(result.orders.count) orders"
            } catch {
                guard !Task.isCancelled, credential == enteredCredential else { return }
                status = (error as? StaffQueue.Unavailable)?.message
                    ?? "Could not refresh the queue. Check your connection and retry."
            }
            request = nil
        }
    }
}

private struct StaffQueue: Decodable {
    let branchId: Int64
    let orders: [Decision]

    struct Decision: Decodable, Identifiable {
        let orderNumber: String
        let state: String
        let deadline: String
        let handler: String?

        var id: String { orderNumber }

        var responseDeadline: String? {
            let iso = ISO8601DateFormatter()
            iso.formatOptions.insert(.withFractionalSeconds)
            let date = iso.date(from: deadline) ?? ISO8601DateFormatter().date(from: deadline)
            guard let date else { return nil }
            let formatter = DateFormatter()
            formatter.locale = Locale(identifier: "en_IN")
            formatter.timeZone = TimeZone(identifier: "Asia/Kolkata")
            formatter.dateFormat = "d MMM, h:mm a 'IST'"
            return formatter.string(from: date)
        }
    }

    struct Unavailable: Error {
        let message: String
    }

    static func load(token: String) async throws -> StaffQueue {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 5
        config.timeoutIntervalForResource = 10
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        let session = URLSession(
            configuration: config,
            delegate: EnvironmentProbe.RejectRedirects(),
            delegateQueue: nil
        )
        defer { session.finishTasksAndInvalidate() }

        var request = URLRequest(url: EnvironmentProbe.origin.appendingPathComponent("api/mobile/v1/staff/order-acceptance"))
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let (data, response) = try await session.data(for: request)
        switch (response as? HTTPURLResponse)?.statusCode {
        case 200:
            return try JSONDecoder().decode(StaffQueue.self, from: data)
        case 401, 403:
            throw Unavailable(message: "Your device session has expired or lost access. Get a new credential.")
        case 404:
            throw Unavailable(message: "The native queue is unavailable in DEV.")
        default:
            throw URLError(.badServerResponse)
        }
    }
}
