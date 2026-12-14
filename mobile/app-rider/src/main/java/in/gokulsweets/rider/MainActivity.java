package in.gokulsweets.rider;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import in.gokulsweets.mobile.core.DeviceCredential;
import in.gokulsweets.mobile.core.PrivateApi;

import org.json.JSONObject;

import java.util.concurrent.Executors;

/** Displays the approved rider’s own jobs and controls their dispatch eligibility. */
public final class MainActivity extends Activity {
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private DeviceCredential vault;
    private EditText credential;
    private TextView status;
    private TextView jobs;
    private boolean busy;
    private boolean foreground;
    private boolean onShift;
    private int revision;
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!foreground) return;
            if (!vault.read().isEmpty()) refresh(onShift ? "HEARTBEAT" : null);
            timer.postDelayed(this, 25_000);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        vault = new DeviceCredential(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        var scroll = new ScrollView(this);
        var content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                var safe = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            }
            return insets;
        });
        var title = new TextView(this);
        title.setText("Rider workspace");
        title.setTextSize(26);
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        content.addView(title);
        credential = new EditText(this);
        credential.setHint("Approved rider credential");
        credential.setSingleLine(true);
        credential.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        credential.setSaveEnabled(false);
        credential.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        credential.setText(vault.read());
        content.addView(credential);
        action(content, "Sign in / Refresh", () -> refresh(null));
        action(content, "Start shift", () -> refresh("ACTIVE"));
        action(content, "Pause shift", () -> refresh("PAUSED"));
        action(content, "End shift", () -> refresh("OFF_DUTY"));
        action(content, "Sign out", this::signOut);
        status = new TextView(this);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setText("Enter the credential approved by your branch supervisor.");
        content.addView(status);
        jobs = new TextView(this);
        content.addView(jobs);
        credential.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                ++revision;
                jobs.setText("");
                if (!text.toString().trim().equals(vault.read())) {
                    String previous = vault.read();
                    vault.clear();
                    onShift = false;
                    if (!previous.isEmpty()) worker.execute(() -> {
                        try { PrivateApi.request("rider/shift", "POST", previous,
                                new JSONObject().put("state", "OFF_DUTY"), null); }
                        catch (Exception ignored) { /* Stale presence expires automatically. */ }
                    });
                }
                status.setText("Refresh to verify the selected rider.");
            }
        });
        scroll.addView(content);
        setContentView(scroll);
    }

    private void action(LinearLayout content, String label, Runnable callback) {
        var button = new Button(this);
        button.setText(label);
        button.setOnClickListener(view -> callback.run());
        content.addView(button);
    }

    private void refresh(String command) {
        if (busy || !foreground) return;
        String token = credential.getText().toString().trim();
        if (!token.matches("[A-Za-z0-9_-]{43}")) {
            status.setText("Enter a valid rider credential.");
            return;
        }
        if (!token.equals(vault.read())) {
            if (command != null) { status.setText("Sign in before changing your shift."); return; }
            vault.clear();
            onShift = false;
        }
        busy = true;
        jobs.setText("");
        int requestRevision = ++revision;
        worker.execute(() -> {
            JSONObject result = null;
            boolean expired = false;
            boolean update = false;
            try {
                if (command != null) PrivateApi.request("rider/shift", "POST", token,
                        new JSONObject().put("state", command), null);
                result = PrivateApi.request("rider/workspace", "GET", token, null, null);
                if (command == null) {
                    try {
                        update = PrivateApi.request("compatibility", "GET", null, null, null)
                                .optInt("recommendedBuild") > BuildConfig.VERSION_CODE;
                    } catch (Exception ignored) { /* Presence and assignments stay available. */ }
                }
            } catch (PrivateApi.Rejected error) {
                expired = error.status == 401 || error.status == 403;
            } catch (Exception ignored) { /* On reconnection, the server will report the shift state. */ }
            final JSONObject workspace = result;
            final boolean invalid = expired;
            final boolean needsUpdate = update;
            runOnUiThread(() -> {
                busy = false;
                if (isDestroyed() || !foreground || requestRevision != revision
                        || !token.equals(credential.getText().toString().trim())) return;
                if (invalid) {
                    vault.clear();
                    onShift = false;
                    credential.setText("");
                    status.setText("Device access expired or was revoked. Ask your supervisor to approve this device.");
                } else if (workspace == null) {
                    status.setText("Could not confirm your shift. Reconnect and refresh before taking a job.");
                } else {
                    if (!token.equals(vault.read())) vault.save(token);
                    String shift = workspace.optString("shift");
                    onShift = "ACTIVE".equals(shift);
                    status.setText(workspace.optString("name") + " · Branch " + workspace.optLong("branchId")
                            + "\n" + shift.replace('_', ' ') + (needsUpdate ? "\nA newer Gokul Rider build is available." : ""));
                    var assignments = workspace.optJSONArray("jobs");
                    StringBuilder detail = new StringBuilder("My deliveries");
                    if (assignments == null || assignments.length() == 0) detail.append("\nNo active assignments.");
                    else for (int index = 0; index < assignments.length(); index++) {
                        var order = assignments.optJSONObject(index);
                        if (order != null) detail.append("\n").append(order.optString("orderNumber"))
                                .append(" · ").append(order.optString("state"));
                    }
                    jobs.setText(detail);
                }
            });
        });
    }

    private void signOut() {
        String token = vault.read();
        ++revision;
        vault.clear();
        onShift = false;
        credential.setText("");
        jobs.setText("");
        status.setText("Signed out. If you were offline, dispatch presence expires automatically.");
        if (!token.isEmpty()) worker.execute(() -> {
            try { PrivateApi.request("rider/shift", "POST", token, new JSONObject().put("state", "OFF_DUTY"), null); }
            catch (Exception ignored) { /* The server expires stale presence independently. */ }
        });
    }

    @Override protected void onStart() {
        super.onStart();
        foreground = true;
        timer.post(poll);
    }

    @Override protected void onStop() {
        foreground = false;
        ++revision;
        timer.removeCallbacks(poll);
        jobs.setText("");
        super.onStop();
    }

    @Override protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }
}
