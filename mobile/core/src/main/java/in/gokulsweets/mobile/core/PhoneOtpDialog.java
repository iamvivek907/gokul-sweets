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
        WorkspaceStyle.add(layout, code, 8);
        TextView status = WorkspaceStyle.text(activity, "Use the number registered by your supervisor.", 14, WorkspaceStyle.MUTED, false);
        status.setAccessibilityLiveRegion(android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE);
        WorkspaceStyle.add(layout, status, 12);
        Button submit = new Button(activity);
        submit.setText("Send SMS code");
        WorkspaceStyle.button(submit, accent, true);
        WorkspaceStyle.add(layout, submit, 12);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("Sign in with mobile number")
                .setView(layout).setNegativeButton("Cancel", null).create();
        String[] challenge = {""};
        dialog.setOnDismissListener(ignored -> dismissed.run());
        submit.setOnClickListener(view -> {
            if (!current.getAsBoolean()) return;
            boolean verifying = !challenge[0].isEmpty();
            String value = (verifying ? code : phone).getText().toString().trim();
            if (verifying ? !value.matches("[0-9]{4,8}") : !value.matches("(?:\\+91)?[6-9][0-9]{9}")) {
                (verifying ? code : phone).setError(verifying ? "Enter the SMS code" : "Enter a valid Indian mobile number");
                return;
            }
            submit.setEnabled(false);
            phone.setEnabled(false);
            code.setEnabled(false);
            status.setText(verifying ? "Verifying…" : "Requesting SMS…");
            String prior = challenge[0];
            worker.execute(() -> {
                String answer = "";
                String message = "Could not complete verification. Try again.";
                try {
                    var body = new JSONObject();
                    if (verifying) body.put("challenge", prior).put("otp", value);
                    else body.put("phone", value);
                    var result = PrivateApi.request(role + "/otp/" + (verifying ? "verify" : "start"), "POST", null, body, null);
                    answer = result.getString(verifying ? "token" : "challenge");
                    if (verifying && !answer.matches("[A-Za-z0-9_-]{43}")) answer = "";
                    if (!verifying && !answer.matches("[0-9a-f-]{36}")) answer = "";
                } catch (PrivateApi.Rejected rejected) {
                    message = switch (rejected.status) {
                        case 404 -> "Phone sign-in is not enabled. Use device sign-in or ask your supervisor.";
                        case 429 -> "Too many requests. Wait before trying again.";
                        case 400, 401, 403 -> "Code invalid or expired, or number is not registered. Start again if needed.";
                        default -> message;
                    };
                } catch (Exception ignored) {}
                String result = answer;
                String feedback = message;
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) return;
                    if (!current.getAsBoolean()) {
                        dialog.dismiss();
                        return;
                    }
                    submit.setEnabled(true);
                    phone.setEnabled(!verifying && result.isEmpty());
                    code.setEnabled(true);
                    if (result.isEmpty()) {
                        status.setText(feedback);
                        if (verifying) code.setText("");
                        return;
                    }
                    if (verifying) {
                        code.setText("");
                        success.accept(result);
                        dialog.dismiss();
                    } else {
                        challenge[0] = result;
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
    }
}
