import SwiftUI

/// Role-scoped SMS verification. The app never receives a provider secret or raw proof.
@MainActor
struct PhoneOtpSignIn: View {
    let role: String
    let onSuccess: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var phase
    @State private var phone = ""
    @State private var code = ""
    @State private var challenge: String?
    @State private var recoveryKey = ""
    @State private var request: Task<Void, Never>?
    @State private var resendAfter = Date.distantPast
    @State private var expiresAt = Date.distantPast
    @State private var recoveryUntil = Date.distantPast
    @State private var preferReceipt = false
    @State private var feedback = "Use the mobile number registered by your supervisor."

    var body: some View {
        NavigationStack {
            Form {
                Section("Registered mobile number") {
                    TextField("10-digit mobile number", text: $phone)
                        .keyboardType(.phonePad)
                        .textContentType(.telephoneNumber)
                        .disabled(challenge != nil || request != nil)
                    TimelineView(.periodic(from: .now, by: 1)) { context in
                        let mode = PhoneOtpRecovery.mode(hasChallenge: challenge != nil, now: context.date,
                            otpUntil: expiresAt, receiptUntil: recoveryUntil, preferReceipt: preferReceipt)
                        if mode == .verify || mode == .expired {
                            TextField("SMS verification code", text: $code)
                                .keyboardType(.numberPad)
                                .textContentType(.oneTimeCode)
                                .disabled(request != nil || mode == .expired)
                        }
                        let expired = mode == .expired
                        let wait = max(0, Int(ceil(resendAfter.timeIntervalSince(context.date))))
                        Button(challenge == nil ? "Send SMS code" : mode == .receipt ? "Recover sign-in" : "Verify and sign in") { submit() }
                            .buttonStyle(.borderedProminent)
                            .controlSize(.large)
                            .disabled(request != nil || expired || (challenge == nil && wait > 0))
                        if challenge != nil {
                            if expired { Text("Code expired. Request a new SMS code.") }
                            Button(wait > 0 ? "Resend in \(wait)s" : "Resend SMS code") {
                                challenge = nil
                                recoveryKey = ""
                                recoveryUntil = .distantPast
                                preferReceipt = false
                                code = ""
                                submit()
                            }.disabled(request != nil || wait > 0)
                            Button("Change mobile number") {
                                challenge = nil
                                recoveryKey = ""
                                recoveryUntil = .distantPast
                                preferReceipt = false
                                code = ""
                                feedback = "Request a new SMS code."
                            }.disabled(request != nil)
                        }
                    }
                    Text(feedback).font(.footnote).foregroundStyle(.secondary)
                }
            }
            .navigationTitle("Mobile sign-in")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("Cancel") {
                        request?.cancel()
                        dismiss()
                    }
                }
            }
        }
        .onDisappear { request?.cancel(); code = "" }
        .onChange(of: phase) { newPhase in
            if newPhase != .active {
                if request != nil && challenge != nil { preferReceipt = true }
                request?.cancel()
                request = nil
                code = ""
                feedback = "Verification paused. Try again."
            }
        }
    }

    private func submit() {
        guard request == nil else { return }
        let prior = challenge
        let priorRecovery = recoveryKey
        let now = Date()
        let mode = PhoneOtpRecovery.mode(hasChallenge: prior != nil, now: now,
            otpUntil: expiresAt, receiptUntil: recoveryUntil, preferReceipt: preferReceipt)
        let receipt = mode == .receipt
        guard prior == nil ? now >= resendAfter : mode != .expired else { return }
        let value = (prior == nil ? phone : code).trimmingCharacters(in: .whitespacesAndNewlines)
        let pattern = prior == nil ? "^(?:\\+91)?[6-9][0-9]{9}$" : "^[0-9]{4,8}$"
        guard receipt || value.range(of: pattern, options: .regularExpression) != nil else {
            feedback = prior == nil ? "Enter a valid Indian mobile number." : "Enter the SMS code."
            return
        }
        if mode == .verify { recoveryUntil = PhoneOtpRecovery.recoveryUntil(now) }
        feedback = receipt ? "Recovering sign-in…" : prior == nil ? "Requesting SMS…" : "Verifying…"
        var body: [String: String] = ["phone": value]
        if let prior {
            body = ["challenge": prior, "recoveryKey": priorRecovery]
            if !receipt { body["otp"] = value }
        }
        request = Task {
            defer { if !Task.isCancelled { request = nil } }
            do {
                let data = try await DeviceAPI.request(
                    role + (prior == nil ? "/otp/start" : "/otp/verify"),
                    method: "POST", body: body, recoveryOnly: receipt)
                guard !Task.isCancelled, phase == .active else { return }
                if prior == nil {
                    struct Result: Decodable { let challenge: String }
                    let result = try JSONDecoder().decode(Result.self, from: data)
                    guard UUID(uuidString: result.challenge) != nil else { throw URLError(.cannotParseResponse) }
                    challenge = result.challenge
                    recoveryKey = UUID().uuidString.lowercased()
                    resendAfter = Date().addingTimeInterval(30)
                    expiresAt = Date().addingTimeInterval(300)
                    feedback = "If the number is registered, an SMS code will arrive. It expires in 5 minutes."
                } else {
                    struct Result: Decodable { let token: String }
                    let result = try JSONDecoder().decode(Result.self, from: data)
                    guard result.token.range(of: "^[A-Za-z0-9_-]{43}$", options: .regularExpression) != nil
                    else { throw URLError(.cannotParseResponse) }
                    guard DeviceAccess.read().isEmpty else { return }
                    code = ""
                    onSuccess(result.token)
                    dismiss()
                }
            } catch {
                guard !Task.isCancelled, phase == .active else { return }
                if let failure = error as? DeviceAPI.Failure {
                    if prior != nil { preferReceipt = failure.status >= 500 }
                    switch failure.status {
                    case 404: feedback = "Phone sign-in is not enabled. Use device sign-in or ask your supervisor."
                    case 429: feedback = "Too many requests. Wait before trying again."
                    case 503: feedback = "Sign-in may have completed. Recover sign-in to try again."
                    case 400, 401, 403: feedback = receipt ? "No completed sign-in found yet. Retry or request a new code." : "Code invalid or expired, or number not registered. Request a new code if needed."
                    default: feedback = "Could not complete verification. Try again."
                    }
                } else {
                    if prior != nil { preferReceipt = true }
                    feedback = "Connection interrupted. Try again or request a new code."
                }
                code = ""
            }
        }
    }
}
