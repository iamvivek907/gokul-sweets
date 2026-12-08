package in.gokulsweets.staff;

import android.app.Activity;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import in.gokulsweets.mobile.core.BuildConfig;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Read-only native acceptance queue for a branch-bound DEV staff device. */
public final class MainActivity extends Activity {
    private static final DateTimeFormatter BUSINESS_TIME =
            DateTimeFormatter.ofPattern("d MMM, h:mm a 'IST'", Locale.ENGLISH)
                    .withZone(ZoneId.of("Asia/Kolkata"));
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private EditText credential;
    private Button refresh;
    private TextView status;
    private LinearLayout rows;
    private int requestVersion;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets safe = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            }
            return insets;
        });

        TextView title = new TextView(this);
        title.setText("Paid order queue");
        title.setTextSize(26);
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        content.addView(title);

        credential = new EditText(this);
        credential.setHint("Staff device credential");
        credential.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        credential.setSingleLine(true);
        credential.setSaveEnabled(false);
        credential.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        content.addView(credential);

        refresh = new Button(this);
        refresh.setText("Load branch queue");
        refresh.setOnClickListener(view -> loadQueue());
        content.addView(refresh);
        status = new TextView(this);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setText("Enter a credential issued from the staff portal.");
        content.addView(status);
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        content.addView(rows);

        scroll.addView(content);
        setContentView(scroll);
    }

    private void loadQueue() {
        String token = credential.getText().toString().trim();
        if (!token.matches("[A-Za-z0-9_-]{43}")) {
            status.setText("Enter a valid staff device credential.");
            return;
        }
        int version = ++requestVersion;
        rows.removeAllViews();
        refresh.setEnabled(false);
        credential.setEnabled(false);
        status.setText("Checking your assigned branch…");
        worker.execute(() -> {
            JSONObject result = null;
            String failure = "Could not refresh the queue. Check your connection and retry.";
            try {
                result = fetchQueue(token);
            } catch (QueueUnavailable error) {
                failure = error.getMessage();
            } catch (IOException | JSONException ignored) {
                // The credential and response are deliberately excluded from logs.
            }
            JSONObject queue = result;
            String message = failure;
            runOnUiThread(() -> {
                if (version != requestVersion || isDestroyed()) return;
                refresh.setEnabled(true);
                credential.setEnabled(true);
                if (queue == null) {
                    status.setText(message);
                    return;
                }
                showQueue(queue);
            });
        });
    }

    private JSONObject fetchQueue(String token) throws IOException, JSONException {
        URL endpoint = new URL(BuildConfig.API_ORIGIN + "/api/mobile/v1/staff/order-acceptance");
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(5_000);
            connection.setReadTimeout(5_000);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("Accept", "application/json");
            int code = connection.getResponseCode();
            if (code == 401 || code == 403) {
                throw new QueueUnavailable("Your device session has expired or lost access. Get a new credential.");
            }
            if (code == 404) throw new QueueUnavailable("The native queue is unavailable in DEV.");
            if (code != 200) throw new IOException("Queue unavailable");
            try (InputStream stream = connection.getInputStream()) {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int count; (count = stream.read(buffer)) != -1;) {
                    if (body.size() + count > 128 * 1024) throw new IOException("Queue too large");
                    body.write(buffer, 0, count);
                }
                return new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            connection.disconnect();
        }
    }

    private void showQueue(JSONObject queue) {
        try {
            long branch = queue.getLong("branchId");
            JSONArray items = queue.getJSONArray("orders");
            status.setText(items.length() == 0
                    ? "No paid orders in the queue for branch " + branch + "."
                    : "Branch " + branch + " · " + items.length() + " orders");
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                String order = item.getString("orderNumber");
                String state = item.getString("state");
                String deadline = OffsetDateTime.parse(item.getString("deadline")).format(BUSINESS_TIME);
                String handler = item.isNull("handler") ? "" : "\nHandled by " + item.optString("handler");
                TextView row = new TextView(this);
                row.setTextSize(16);
                row.setPadding(0, 20, 0, 12);
                row.setText(order + " · " + state + "\nResponse deadline " + deadline + handler);
                rows.addView(row);
            }
        } catch (JSONException | java.time.DateTimeException invalid) {
            rows.removeAllViews();
            status.setText("The queue response was incomplete. Refresh to try again.");
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (credential == null) return;
        requestVersion++;
        credential.setText("");
        credential.setEnabled(true);
        refresh.setEnabled(true);
        rows.removeAllViews();
        status.setText("Enter a credential issued from the staff portal.");
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }

    private static final class QueueUnavailable extends IOException {
        QueueUnavailable(String message) {
            super(message);
        }
    }
}
