package in.gokulsweets.mobile.core;

/** Receipt recovery is independent of the original OTP deadline and never renews itself. */
public final class PhoneOtpRecovery {
    private PhoneOtpRecovery() {}
    public enum Mode { START, VERIFY, RECEIPT, EXPIRED }

    // Five-minute backend receipt lifetime plus the maximum server verification response window.
    public static long recoveryUntil(long attemptAt) {
        return attemptAt + 315_000L;
    }

    public static Mode mode(boolean hasChallenge, long now, long otpUntil,
                            long receiptUntil, boolean preferReceipt) {
        if (!hasChallenge) return Mode.START;
        if (receiptUntil > now && (preferReceipt || now >= otpUntil)) return Mode.RECEIPT;
        return now < otpUntil ? Mode.VERIFY : Mode.EXPIRED;
    }
}
