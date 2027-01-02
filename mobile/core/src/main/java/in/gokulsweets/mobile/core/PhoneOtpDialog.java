package in.gokulsweets.mobile.core;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Native phone verification with bounded requests and no persistent OTP or challenge storage. */
public final class PhoneOtpDialog {
    private PhoneOtpDialog() {}

    public static void show(Activity activity, String role, int accent, Executor worker,
                            BooleanSupplier current, Consumer<String> success, Runnable dismissed) {
        var layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        int inset = WorkspaceStyle.dp(activity, 20);
        layout.setPadding(inset, inset, inset, inset);
        var phone = new EditText(activity);
        phone.setHint("10-digit registered mobile number");
        phone.setInputType(InputType.TYPE_CLASS_PHONE);
        phone.setSingleLine(true);
        phone.setSaveEnabled(false);
        WorkspaceStyle.field(phone, accent);
        layout.addView(phone);
        var code = new EditText(activity);
        code.setHint("SMS verification code");
        code.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        code.setSaveEnabled(false);
        code.setSingleLine(true);
        WorkspaceStyle.field(code, accent);
        code.setVisibility(android.view.View.GONE);
        if (android.os.Build.VERSION.SDK_INT >= 26) code.setAutofillHints("smsOTPCode");
        WorkspaceStyle.add(layout, code, 8);
        TextView status = WorkspaceStyle.text(activity, "Use the number registered by your supervisor.", 14, WorkspaceStyle.MUTED, false);
        status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        WorkspaceStyle.add(layout, status, 12);
        Button submit = new Button(activity);
        submit.setText("Send SMS code");
        WorkspaceStyle.button(submit, accent, true);
        WorkspaceStyle.add(layout, submit, 12);
        Button resend = new Button(activity);
        resend.setText("Resend SMS code");
        WorkspaceStyle.button(resend, accent, false);
        resend.setVisibility(android.view.View.GONE);
        WorkspaceStyle.add(layout, resend, 8);
        Button change = new Button(activity);
        change.setText("Change mobile number");
        WorkspaceStyle.button(change, accent, false);
        change.setVisibility(android.view.View.GONE);
        WorkspaceStyle.add(layout, change, 8);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("Sign in with mobile number")
                .setView(layout).setNegativeButton("Cancel", null).create();
        String[] challenge = {""};
        String[] recoveryKey = {""};
        long[] resendAt = {0};
        long[] expiresAt = {0};
        long[] recoveryUntil = {0};
        boolean[] preferReceipt = {false};
        boolean[] pending = {false};
        var timer = new android.os.Handler(android.os.Looper.getMainLooper());
        Runnable tick = new Runnable() {
            @Override public void run() {
                if (!dialog.isShowing()) return;
                long now = android.os.SystemClock.elapsedRealtime();
                long wait = Math.max(0, (resendAt[0] - now + 999) / 1000);
                boolean verifying = !challenge[0].isEmpty();
                resend.setEnabled(!pending[0] && wait == 0);
                resend.setText(wait > 0 ? "Resend in " + wait + "s" : "Resend SMS code");
                var mode = PhoneOtpRecovery.mode(verifying, now, expiresAt[0], recoveryUntil[0], preferReceipt[0]);
                submit.setEnabled(!pending[0] && (verifying ? mode != PhoneOtpRecovery.Mode.EXPIRED : wait == 0));
                if (verifying && !pending[0]) {
                    boolean receipt = mode == PhoneOtpRecovery.Mode.RECEIPT;
                    submit.setText(receipt ? "Recover sign-in" : "Verify and sign in");
                    code.setVisibility(receipt ? android.view.View.GONE : android.view.View.VISIBLE);
                    if (mode == PhoneOtpRecovery.Mode.EXPIRED)
                        status.setText("Code expired. Request a new SMS code.");
                }
                timer.postDelayed(this, 1000);
            }
        };
        Runnable reset = () -> {
            challenge[0] = "";
            recoveryKey[0] = "";
            recoveryUntil[0] = 0;
            preferReceipt[0] = false;
            code.setText("");
            code.setVisibility(android.view.View.GONE);
            resend.setVisibility(android.view.View.GONE);
            change.setVisibility(android.view.View.GONE);
            phone.setEnabled(true);
            submit.setText("Send SMS code");
            submit.setEnabled(android.os.SystemClock.elapsedRealtime() >= resendAt[0]);
        };
        dialog.setOnDismissListener(ignored -> {
            timer.removeCallbacks(tick);
            dismissed.run();
        });
        change.setOnClickListener(view -> {
            if (pending[0]) return;
            reset.run();
            phone.requestFocus();
            status.setText("Enter your registered number to request a new code.");
        });
        resend.setOnClickListener(view -> {
            if (pending[0] || android.os.SystemClock.elapsedRealtime() < resendAt[0]) return;
            reset.run();
            submit.performClick();
        });
        submit.setOnClickListener(view -> {
            if (!current.getAsBoolean() || pending[0]) return;
            boolean verifying = !challenge[0].isEmpty();
            long now = android.os.SystemClock.elapsedRealtime();
            var mode = PhoneOtpRecovery.mode(verifying, now, expiresAt[0], recoveryUntil[0], preferReceipt[0]);
            boolean receipt = mode == PhoneOtpRecovery.Mode.RECEIPT;
            if (verifying ? mode == PhoneOtpRecovery.Mode.EXPIRED : now < resendAt[0]) return;
            String value = (verifying ? code : phone).getText().toString().trim();
            if (!receipt && (verifying ? !value.matches("[0-9]{4,8}") : !value.matches("(?:\\+91)?[6-9][0-9]{9}"))) {
                (verifying ? code : phone).setError(verifying ? "Enter the SMS code" : "Enter a valid Indian mobile number");
                return;
            }
            if (verifying && !receipt) recoveryUntil[0] = PhoneOtpRecovery.recoveryUntil(now);
            pending[0] = true;
            submit.setEnabled(false);
            resend.setEnabled(false);
            change.setEnabled(false);
            phone.setEnabled(false);
            code.setEnabled(false);
            status.setText(receipt ? "Recovering sign-in…" : verifying ? "Verifying…" : "Requesting SMS…");
            String prior = challenge[0];
            String priorRecovery = recoveryKey[0];
            worker.execute(() -> {
                String answer = "";
                String message = "Could not complete verification. Try again.";
                boolean uncertain = false;
                try {
                    var body = new JSONObject();
                    if (verifying) {
                        body.put("challenge", prior).put("recoveryKey", priorRecovery);
                        if (receipt) body.put("recoveryOnly", true);
                        else body.put("otp", value);
                    }
                    else body.put("phone", value);
                    var result = PrivateApi.request(role + "/otp/" + (verifying ? "verify" : "start"), "POST", null, body, null);
                    answer = result.getString(verifying ? "token" : "challenge");
                    if (verifying && !answer.matches("[A-Za-z0-9_-]{43}")) { answer = ""; uncertain = true; }
                    if (!verifying && !answer.matches("[0-9a-f-]{36}")) answer = "";
                } catch (PrivateApi.Rejected rejected) {
                    uncertain = rejected.status >= 500;
                    message = switch (rejected.status) {
                        case 404 -> "Phone sign-in is not enabled. Use device sign-in or ask your supervisor.";
                        case 429 -> "Too many requests. Wait before trying again.";
                        case 503 -> "Sign-in may have completed. Recover sign-in to try again.";
                        case 400, 401, 403 -> receipt ? "No completed sign-in found yet. Retry or request a new code." : "Code invalid or expired, or number is not registered. Start again if needed.";
                        default -> message;
                    };
                } catch (Exception ignored) { uncertain = true; }
                boolean ambiguous = uncertain;
                String result = answer;
                String feedback = message;
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
                    if (!current.getAsBoolean()) {
                        dialog.dismiss();
                        return;
                    }
                    pending[0] = false;
                    submit.setEnabled(true);
                    change.setEnabled(true);
                    phone.setEnabled(!verifying && result.isEmpty());
                    code.setEnabled(true);
                    if (result.isEmpty()) {
                        status.setText(feedback);
                        if (verifying) {
                            code.setText("");
                            preferReceipt[0] = ambiguous;
                            var next = PhoneOtpRecovery.mode(true, android.os.SystemClock.elapsedRealtime(), expiresAt[0], recoveryUntil[0], preferReceipt[0]);
                            submit.setText(next == PhoneOtpRecovery.Mode.RECEIPT ? "Recover sign-in" : "Verify and sign in");
                            submit.setEnabled(next != PhoneOtpRecovery.Mode.EXPIRED);
                            code.setVisibility(next == PhoneOtpRecovery.Mode.RECEIPT ? android.view.View.GONE : android.view.View.VISIBLE);
                        }
                        return;
                    }
                    if (verifying) {
                        code.setText("");
                        success.accept(result);
                        dialog.dismiss();
                    } else {
                        challenge[0] = result;
                        recoveryKey[0] = java.util.UUID.randomUUID().toString();
                        long received = android.os.SystemClock.elapsedRealtime();
                        resendAt[0] = received + 30_000;
                        expiresAt[0] = received + 300_000;
                        resend.setVisibility(android.view.View.VISIBLE);
                        resend.setEnabled(false);
                        change.setVisibility(android.view.View.VISIBLE);
                        phone.setEnabled(false);
                        code.setVisibility(android.view.View.VISIBLE);
                        code.requestFocus();
                        submit.setText("Verify and sign in");
                        status.setText("If the number is registered, an SMS code will arrive. The code expires in 5 minutes.");
                    }
                });
            });
        });
        dialog.show();
        timer.post(tick);
    }
}
