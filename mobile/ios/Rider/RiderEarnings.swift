import SwiftUI

/// Rider-owned earnings and payout data from the current approved device session.
struct RiderEarnings: Decodable {
    struct Estimate: Decodable { let today: Decimal; let week: Decimal; let today_deliveries: Int }
    struct Balance: Decodable { let available: Decimal; let requested: Decimal; let paid: Decimal }
    struct Destination: Decodable { let method: String?; let label: String?; let version: String? }
    struct Trip: Decodable, Identifiable {
        let id: String; let updated_at: String; let estimated_payout: Decimal?
        let confirmed: Decimal?; let deliveries: Int
    }
    struct Request: Decodable, Identifiable {
        let id: String; let amount: Decimal; let method: String; let state: String
        let requested_at: String; let resolved_at: String?; let reference: String?
    }
    let estimates: Estimate
    let balances: Balance
    let destination: Destination
    let onlineConfigured: Bool
    let trips: [Trip]
    let requests: [Request]

    static func rupees(_ amount: Decimal) -> String {
        amount.formatted(.currency(code: "INR").locale(Locale(identifier: "en_IN")))
    }

    static func businessDay(_ timestamp: String) -> String? {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions.insert(.withFractionalSeconds)
        guard let date = formatter.date(from: timestamp) ?? ISO8601DateFormatter().date(from: timestamp) else { return nil }
        let business = DateFormatter()
        business.locale = Locale(identifier: "en_IN")
        business.timeZone = TimeZone(identifier: "Asia/Kolkata")
        business.dateStyle = .medium
        return business.string(from: date)
    }
}

@MainActor
struct RiderPayoutSection: View {
    let earnings: RiderEarnings?
    let profile: Bool
    let token: String
    let reload: () async -> Void
    @State private var message = ""
    @State private var mode: String?
    @State private var value = ""
    @State private var account = ""
    @State private var repeatAccount = ""
    @State private var ifsc = ""
    @State private var cash = false
    @State private var week = false
    @State private var busy = false
    @State private var pending: [String: String]?

    var body: some View {
        if profile {
            Section("Payout details") {
                Text(earnings?.destination.label ?? "No payout account saved")
                Button("Add UPI ID") { start("UPI") }.disabled(earnings?.onlineConfigured != true)
                Button("Add bank account") { start("BANK") }.disabled(earnings?.onlineConfigured != true)
                if earnings?.onlineConfigured == false { Text("Online payout setup is unavailable. Cash is available.").font(.footnote) }
                if mode == "UPI" || mode == "BANK" { editor }
                Text(message).foregroundStyle(.secondary)
            }
        } else {
            Section("Earnings") {
                if let earnings {
                    Text(RiderEarnings.rupees(earnings.balances.available)).font(.largeTitle.bold())
                    Text("Available to withdraw").font(.subheadline)
                    Text("Requested \(RiderEarnings.rupees(earnings.balances.requested)) · Paid \(RiderEarnings.rupees(earnings.balances.paid))")
                    if let pending {
                        Button("Retry the same request") { Task { await send("rider/payouts", pending) } }.disabled(busy)
                    } else if earnings.balances.available > 0 && earnings.balances.requested == 0 {
                        Button("Request payout") { start("REQUEST"); cash = !earnings.onlineConfigured || earnings.destination.version == nil }
                            .buttonStyle(.borderedProminent)
                    }
                    if mode == "REQUEST" {
                        TextField("Amount in rupees", text: $value).keyboardType(.decimalPad)
                        if earnings.onlineConfigured, let label = earnings.destination.label {
                            Text("Online account: \(label)")
                            Toggle("Collect cash from branch", isOn: $cash)
                        }
                        Button("Confirm request") {
                            guard let amount = Decimal(string: value, locale: .current), amount > 0,
                                  amount <= earnings.balances.available else {
                                message = "Enter an amount within your available balance."
                                return
                            }
                            let collectCash = cash || !earnings.onlineConfigured || earnings.destination.version == nil
                            var data = ["id": UUID().uuidString.lowercased(), "amount": NSDecimalNumber(decimal: amount).stringValue,
                                        "method": collectCash ? "CASH" : (earnings.destination.method ?? "CASH")]
                            if !collectCash { data["version"] = earnings.destination.version }
                            pending = data
                            mode = nil
                            Task { await send("rider/payouts", data) }
                        }.disabled(busy)
                    }
                } else { Text("Earnings unavailable") }
                Text(message).foregroundStyle(.secondary)
                Button("Refresh earnings") { Task { await reload() } }.disabled(busy)
            }
            if let earnings {
                Section("Trip breakdown") {
                    Picker("Period", selection: $week) {
                        Text("Today").tag(false)
                        Text("This week").tag(true)
                    }.pickerStyle(.segmented)
                    Text("Estimate \(RiderEarnings.rupees(week ? earnings.estimates.week : earnings.estimates.today))").font(.headline)
                    let today = RiderEarnings.businessDay(ISO8601DateFormatter().string(from: .now))
                    ForEach(earnings.trips.filter { week || RiderEarnings.businessDay($0.updated_at) == today }) { trip in
                        let amount = (trip.confirmed ?? trip.estimated_payout).map { RiderEarnings.rupees($0) + (trip.confirmed == nil ? " estimated" : " confirmed") }
                        Text("\(trip.deliveries) delivered · \(amount ?? "Amount unavailable")")
                    }
                }
                Section("Payout history") {
                    if earnings.requests.isEmpty { Text("No payout requests yet.") }
                    ForEach(earnings.requests) { item in
                        Text("\(RiderEarnings.rupees(item.amount)) · \(item.state.capitalized) · \(item.method)")
                        Text([RiderEarnings.businessDay(item.resolved_at ?? item.requested_at), item.reference]
                            .compactMap { $0 }.joined(separator: " · ")).foregroundStyle(.secondary)
                    }
                }
            }
        }
    }

    private var editor: some View {
        Group {
            TextField(mode == "BANK" ? "Account holder" : "UPI ID", text: $value).autocorrectionDisabled()
            if mode == "BANK" {
                SecureField("Account number", text: $account).keyboardType(.numberPad)
                SecureField("Re-enter account number", text: $repeatAccount).keyboardType(.numberPad)
                TextField("IFSC", text: $ifsc).textInputAutocapitalization(.characters).autocorrectionDisabled()
            }
            Button("Save payout details") {
                guard let mode else { return }
                guard mode != "BANK" || (!account.isEmpty && account == repeatAccount) else {
                    message = "Enter matching account numbers."
                    return
                }
                let data = mode == "BANK" ? ["method": mode, "holder": value, "account": account, "ifsc": ifsc]
                                          : ["method": mode, "upi": value]
                Task { await send("rider/payouts/destination", data) }
            }.disabled(busy || value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            Button("Cancel", role: .cancel) { start(nil) }.disabled(busy)
        }
    }

    private func start(_ newMode: String?) {
        value = ""; account = ""; repeatAccount = ""; ifsc = ""; message = ""
        mode = newMode
    }

    private func send(_ path: String, _ body: [String: String]) async {
        guard !busy, token == DeviceAccess.read() else { return }
        busy = true
        defer { busy = false }
        do {
            _ = try await DeviceAPI.request(path, method: "POST", token: token, body: body)
            guard token == DeviceAccess.read() else { return }
            pending = nil
            start(nil)
            message = "Saved"
        } catch {
            if let failure = error as? DeviceAPI.Failure, [400, 409].contains(failure.status) {
                pending = nil
                message = "Check the details or refresh your available balance."
            } else {
                message = "Could not confirm the update. Check your connection and retry."
            }
        }
        await reload()
    }
}
