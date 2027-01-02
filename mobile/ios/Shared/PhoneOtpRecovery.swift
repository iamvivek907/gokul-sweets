import Foundation

/// Receipt recovery is independent of the original OTP deadline and never renews itself.
enum PhoneOtpRecovery {
    enum Mode { case start, verify, receipt, expired }

    static func recoveryUntil(_ attemptAt: Date) -> Date {
        attemptAt.addingTimeInterval(315)
    }

    static func mode(hasChallenge: Bool, now: Date, otpUntil: Date,
                     receiptUntil: Date, preferReceipt: Bool) -> Mode {
        if !hasChallenge { return .start }
        if receiptUntil > now && (preferReceipt || now >= otpUntil) { return .receipt }
        return now < otpUntil ? .verify : .expired
    }
}
