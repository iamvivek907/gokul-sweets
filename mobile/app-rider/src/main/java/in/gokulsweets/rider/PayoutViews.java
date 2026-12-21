package in.gokulsweets.rider;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import in.gokulsweets.mobile.core.PrivateApi;
import in.gokulsweets.mobile.core.WorkspaceStyle;

import org.json.JSONObject;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/** Keeps payout screens and pending writes scoped to the current device session. */
final class PayoutViews {
    private final Activity activity;
    private final Executor worker;
    private final Supplier<String> credential;
    private final NumberFormat money =
            NumberFormat.getCurrencyInstance(Locale.forLanguageTag("en-IN"));
    private final TextView tile;
    private final LinearLayout earnings;
    private final LinearLayout profile;
    private final TextView notice;
    private final TextView destination;
    private final TextView settingsNotice;
    private JSONObject dashboard;
    private JSONObject uncertain;
    private boolean working;
    private boolean week;
    private long generation;
    private AlertDialog dialog;

    PayoutViews(
            Activity activity,
            Executor worker,
            Supplier<String> credential,
            LinearLayout today,
            LinearLayout earnings,
            LinearLayout profile) {
        this.activity = activity;
        this.worker = worker;
        this.credential = credential;
        this.earnings = earnings;
        this.profile = profile;
        var hero = WorkspaceStyle.surface(activity, WorkspaceStyle.RIDER, 18);
        WorkspaceStyle.add(today, hero, 8);
        WorkspaceStyle.add(
                hero, WorkspaceStyle.text(activity, "Estimated today", 14, 0xffe9f5ef, true), 0);
        tile = WorkspaceStyle.text(activity, "Unavailable", 25, 0xffffffff, true);
        WorkspaceStyle.add(hero, tile, 6);
        notice = WorkspaceStyle.text(activity, "", 14, WorkspaceStyle.MUTED, false);
        notice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        destination =
                WorkspaceStyle.text(
                        activity, "No payout details loaded", 16, WorkspaceStyle.INK, false);
        WorkspaceStyle.add(profile, destination, 8);
        settingsNotice = WorkspaceStyle.text(activity, "", 14, WorkspaceStyle.MUTED, false);
        settingsNotice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        WorkspaceStyle.add(profile, settingsNotice, 4);
        WorkspaceStyle.setting(button(profile, "Add UPI ID", () -> edit("UPI"), false), WorkspaceStyle.RIDER);
        WorkspaceStyle.setting(button(profile, "Add bank account", () -> edit("BANK"), false), WorkspaceStyle.RIDER);
        render();
    }

    void reset() {
        generation++;
        working = false;
        dashboard = null;
        uncertain = null;
        week = false;
        if (dialog != null) dialog.dismiss();
        notice.setText("");
        render();
    }

    void refresh() {
        send("rider/payouts", null);
    }

    private void send(String path, JSONObject body) {
        String token = credential.get();
        if (token.isEmpty() || working) return;
        working = true;
        long requestGeneration = generation;
        worker.execute(
                () -> {
                    JSONObject result = null;
                    int rejection = 0;
                    try {
                        if (body != null) PrivateApi.request(path, "POST", token, body, null);
                        result = PrivateApi.request("rider/payouts", "GET", token, null, null);
                    } catch (PrivateApi.Rejected error) {
                        rejection = error.status;
                    } catch (Exception ignored) {
                        // The same request ID is retained when the response is uncertain.
                    }
                    JSONObject current = result;
                    int status = rejection;
                    activity.runOnUiThread(
                            () -> {
                                if (activity.isDestroyed()
                                        || requestGeneration != generation
                                        || !token.equals(credential.get())) return;
                                working = false;
                                if (current == null) {
                                    if (status >= 400
                                            && status < 500
                                            && status != 408
                                            && status != 429
                                            && body == uncertain) uncertain = null;
                                    notice.setText(
                                            status == 409
                                                    ? "Check your available balance and saved account, then refresh."
                                                    : "Could not confirm payout details. Check your connection and retry.");
                                } else {
                                    dashboard = current;
                                    if (body != null && body == uncertain) uncertain = null;
                                    var requests = current.optJSONArray("requests");
                                    if (uncertain != null && requests != null)
                                        for (int i = 0; i < requests.length(); i++) {
                                            JSONObject request = requests.optJSONObject(i);
                                            if (request != null
                                                    && request.optString("id")
                                                            .equals(uncertain.optString("id"))) {
                                                uncertain = null;
                                                break;
                                            }
                                        }
                                    notice.setText(body == null ? "" : "Saved");
                                }
                                render();
                            });
                });
    }

    private void render() {
        var estimates = dashboard == null ? new JSONObject() : dashboard.optJSONObject("estimates");
        var balance = dashboard == null ? new JSONObject() : dashboard.optJSONObject("balances");
        var saved = dashboard == null ? new JSONObject() : dashboard.optJSONObject("destination");
        tile.setText(
                money(estimates, "today")
                        + (dashboard == null
                                ? ""
                                : " · " + estimates.optInt("today_deliveries") + " delivered"));
        destination.setText(saved.optString("label", "No payout account saved"));
        destination.setEnabled(dashboard != null);
        settingsNotice.setText(notice.getText());
        earnings.removeAllViews();
        WorkspaceStyle.add(
                earnings,
                WorkspaceStyle.text(activity, "Earnings", 28, WorkspaceStyle.INK, true),
                0);
        WorkspaceStyle.add(earnings, notice, 4);
        var card = WorkspaceStyle.surface(activity, 0xffffffff, 18);
        WorkspaceStyle.add(earnings, card, 10);
        label(card, "Available to withdraw  " + money(balance, "available"), true);
        label(
                card,
                "Requested  "
                        + money(balance, "requested")
                        + "     Paid  "
                        + money(balance, "paid"),
                false);
        if (uncertain != null)
            button(
                    card,
                    "Retry the same payout request",
                    () -> send("rider/payouts", uncertain),
                    true);
        else if (balance.optDouble("available", 0) > 0 && balance.optDouble("requested", 0) == 0)
            button(card, "Request payout", this::request, true);
        button(
                earnings,
                week ? "Show today" : "Show this week",
                () -> {
                    week = !week;
                    render();
                },
                false);
        label(
                earnings,
                (week ? "This week’s estimate  " : "Today’s estimate  ")
                        + money(estimates, week ? "week" : "today"),
                true);
        var trips = dashboard == null ? null : dashboard.optJSONArray("trips");
        String today = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Kolkata")).toString();
        if (trips != null)
            for (int i = 0; i < trips.length(); i++) {
                var trip = trips.optJSONObject(i);
                if (trip == null) continue;
                String utc = trip.optString("updated_at");
                String date = utc;
                try {
                    date =
                            java.time.Instant.parse(utc)
                                    .atZone(java.time.ZoneId.of("Asia/Kolkata"))
                                    .toLocalDate()
                                    .toString();
                } catch (java.time.DateTimeException ignored) {
                    /* Older server date format. */
                }
                if (week || date.startsWith(today))
                    label(
                            earnings,
                            date
                                    + " · "
                                    + trip.optInt("deliveries")
                                    + " delivered · "
                                    + (trip.isNull("confirmed")
                                            ? (trip.isNull("estimated_payout")
                                                    ? "Amount unavailable"
                                                    : money(trip, "estimated_payout")
                                                            + " estimated")
                                            : money(trip, "confirmed") + " confirmed"),
                            false);
            }
        label(earnings, "Payout history", true);
        var rows = dashboard == null ? null : dashboard.optJSONArray("requests");
        if (rows != null)
            for (int i = 0; i < rows.length(); i++) {
                var row = rows.optJSONObject(i);
                if (row == null) continue;
                String state = row.optString("state").toLowerCase(Locale.ENGLISH);
                String reference = row.optString("reference", "");
                String date = row.optString("resolved_at", row.optString("requested_at"));
                label(
                        earnings,
                        money(row, "amount")
                                + " · "
                                + state
                                + " · "
                                + row.optString("method")
                                + (date.length() >= 10 ? "\n" + date.substring(0, 10) : "")
                                + (reference.isEmpty() ? "" : " · " + reference),
                        false);
            }
        button(earnings, "Refresh earnings", this::refresh, false);
    }

    private void request() {
        if (dashboard == null) return;
        var saved = dashboard.optJSONObject("destination");
        var balances = dashboard.optJSONObject("balances");
        var form = form();
        var amount =
                field(
                        form,
                        "Amount in rupees",
                        InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        var cash = new android.widget.CheckBox(activity);
        cash.setText("Collect cash from branch");
        boolean canPayOnline =
                dashboard.optBoolean("onlineConfigured") && !saved.optString("method").isEmpty();
        cash.setChecked(!canPayOnline);
        cash.setEnabled(canPayOnline);
        form.addView(cash);
        dialog =
                new AlertDialog.Builder(activity)
                        .setTitle("Request payout")
                        .setMessage(
                                "Available: "
                                        + money(balances, "available")
                                        + "\nOnline payment: "
                                        + saved.optString("label", "No account saved"))
                        .setView(form)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Request", null)
                        .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                        view -> {
                            try {
                                var value = new BigDecimal(amount.getText().toString().trim());
                                if (value.signum() <= 0
                                        || value.scale() > 2
                                        || value.compareTo(
                                                        new BigDecimal(
                                                                balances.optString("available")))
                                                > 0) {
                                    amount.setError(
                                            "Enter an amount within your available balance.");
                                    return;
                                }
                                uncertain =
                                        new JSONObject()
                                                .put("id", UUID.randomUUID().toString())
                                                .put("amount", value.toPlainString())
                                                .put(
                                                        "method",
                                                        cash.isChecked()
                                                                ? "CASH"
                                                                : saved.optString("method"))
                                                .put(
                                                        "version",
                                                        cash.isChecked()
                                                                ? JSONObject.NULL
                                                                : saved.optString("version"));
                                send("rider/payouts", uncertain);
                                dialog.dismiss();
                            } catch (Exception invalid) {
                                amount.setError("Enter an amount in rupees.");
                            }
                        });
    }

    private void edit(String method) {
        if (dashboard == null || !dashboard.optBoolean("onlineConfigured")) {
            dialog =
                    new AlertDialog.Builder(activity)
                            .setMessage(
                                    "Online payout setup is unavailable. You can still request cash.")
                            .setPositiveButton("OK", null)
                            .show();
            return;
        }
        var form = form();
        boolean bank = "BANK".equals(method);
        var first = field(form, bank ? "Account holder" : "UPI ID", InputType.TYPE_CLASS_TEXT);
        var account = bank ? field(form, "Account number", InputType.TYPE_CLASS_NUMBER) : null;
        var repeat =
                bank ? field(form, "Re-enter account number", InputType.TYPE_CLASS_NUMBER) : null;
        var ifsc =
                bank
                        ? field(
                                form,
                                "IFSC",
                                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS)
                        : null;
        dialog =
                new AlertDialog.Builder(activity)
                        .setTitle(bank ? "Bank account" : "UPI ID")
                        .setView(form)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Save", null)
                        .create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(
                        view -> {
                            if (working) return;
                            try {
                                String name = first.getText().toString().trim();
                                if (name.isEmpty()
                                        || (!bank
                                                && !name.matches(
                                                        "[a-zA-Z0-9._-]{2,128}@[a-zA-Z0-9.-]{2,64}"))) {
                                    first.setError(
                                            bank
                                                    ? "Enter the account holder name."
                                                    : "Enter a valid UPI ID.");
                                    return;
                                }
                                var body = new JSONObject().put("method", method);
                                if (bank) {
                                    String number = account.getText().toString();
                                    if (!number.matches("[0-9]{6,24}")
                                            || !number.equals(repeat.getText().toString())) {
                                        repeat.setError("Enter matching account numbers.");
                                        return;
                                    }
                                    String code =
                                            ifsc.getText()
                                                    .toString()
                                                    .trim()
                                                    .toUpperCase(Locale.ROOT);
                                    if (!code.matches("[A-Z]{4}0[A-Z0-9]{6}")) {
                                        ifsc.setError("Enter a valid IFSC.");
                                        return;
                                    }
                                    body.put("holder", name)
                                            .put("account", number)
                                            .put("ifsc", code);
                                } else body.put("upi", name);
                                send("rider/payouts/destination", body);
                                dialog.dismiss();
                            } catch (org.json.JSONException invalid) {
                                first.setError("Check your payout details.");
                            }
                        });
    }

    private LinearLayout form() {
        var form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        int padding = WorkspaceStyle.dp(activity, 20);
        form.setPadding(padding, padding, padding, 0);
        return form;
    }

    private EditText field(LinearLayout form, String title, int type) {
        var input = new EditText(activity);
        input.setHint(title);
        input.setInputType(type);
        input.setSingleLine(true);
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        WorkspaceStyle.field(input, WorkspaceStyle.RIDER);
        WorkspaceStyle.add(form, input, 8);
        return input;
    }

    private String money(JSONObject data, String key) {
        if (data == null || data.isNull(key)) return "Unavailable";
        try {
            return money.format(new BigDecimal(data.optString(key)));
        } catch (NumberFormatException invalid) {
            return "Unavailable";
        }
    }

    private void label(LinearLayout parent, String text, boolean bold) {
        WorkspaceStyle.add(
                parent,
                WorkspaceStyle.text(activity, text, bold ? 17 : 14, WorkspaceStyle.INK, bold),
                8);
    }

    private Button button(LinearLayout parent, String text, Runnable action, boolean primary) {
        var button = new Button(activity);
        button.setText(text);
        WorkspaceStyle.button(button, WorkspaceStyle.RIDER, primary);
        button.setOnClickListener(view -> action.run());
        WorkspaceStyle.add(parent, button, 6);
        return button;
    }
}
