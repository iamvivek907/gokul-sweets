package in.gokulsweets.staff;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.firebase.FirebaseApp;
import com.google.firebase.messaging.FirebaseMessaging;

import in.gokulsweets.mobile.core.DeviceCredential;
import in.gokulsweets.mobile.core.PrivateApi;
import in.gokulsweets.mobile.core.WorkspaceStyle;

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
import java.util.HashMap;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Operates the paid-order queue for a branch-bound staff device. */
public final class MainActivity extends Activity {
    private static final DateTimeFormatter BUSINESS_TIME =
            DateTimeFormatter.ofPattern("d MMM, h:mm a 'IST'", Locale.ENGLISH)
                    .withZone(ZoneId.of("Asia/Kolkata"));
    private static final String SESSION_EXPIRED =
            "Your device session expired or lost access. Ask your supervisor to approve it again.";
    private static final String CREDENTIAL_PROMPT =
            "Enter the username and device password shown when this phone was approved.";
    // A new read must be able to start while a cancelled connection unwinds.
    private final ExecutorService worker = Executors.newCachedThreadPool();
    private LinearLayout loginPanel;
    private View loginBanner;
    private TextView workspaceHeading;
    private EditText username;
    private EditText password;
    private boolean signingIn;
    private Button refresh;
    private TextView status;
    private LinearLayout rows;
    private LinearLayout queueControls;
    private LinearLayout queueFilter;
    private int filterIndex;
    private final String[] queueScopes = {"pending", "preparing", "ready", "handled"};
    private LinearLayout pickupRows;
    private LinearLayout navigation;
    private static final int[] TAB_ICONS = {
        in.gokulsweets.mobile.core.R.drawable.workspace_tab_orders,
        in.gokulsweets.mobile.core.R.drawable.workspace_tab_pickups,
        in.gokulsweets.mobile.core.R.drawable.workspace_tab_profile,
    };
    private int tab;
    private boolean handingOver;
    private android.app.Dialog handover;
    private LinearLayout pageControls;
    private EditText orderSearch;
    private Button previousPage;
    private Button nextPage;
    private TextView pageSummary;
    private int queuePage;
    private String renderedQueue;
    private final java.util.Map<Integer, String> queueCursors = new java.util.HashMap<>();
    private String activeSearch = "";
    private LinearLayout settings;
    private Button installLink;
    private QueueRequest activeRequest;
    private DeviceCredential vault;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final HashMap<String, DecisionAttempt> attempts = new HashMap<>();
    private boolean deciding;
    private boolean foreground;
    private boolean updateAvailable;
    private long lastCompatibilityCheck;
    private final Runnable poll =
            new Runnable() {
                @Override
                public void run() {
                    if (!foreground) return;
                    if (!deciding && activeRequest == null && !vault.read().isEmpty()) loadQueue();
                    timer.postDelayed(this, 12_000);
                }
            };

    private record DecisionAttempt(String action, String reason, String id) {}

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        vault = new DeviceCredential(this);
        StaffNotifications.channels(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);

        var root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(WorkspaceStyle.PAPER);
        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        root.setOnApplyWindowInsetsListener(
                (view, insets) -> {
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        android.graphics.Insets safe =
                                insets.getInsets(
                                        WindowInsets.Type.systemBars()
                                                | WindowInsets.Type.displayCutout());
                        view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                    }
                    return insets;
                });

        content.setBackgroundColor(WorkspaceStyle.PAPER);
        scroll.setBackgroundColor(WorkspaceStyle.PAPER);
        scroll.setFillViewport(true);
        loginBanner =
                WorkspaceStyle.banner(
                        this,
                        getString(in.gokulsweets.mobile.core.R.string.workspace_staff_title),
                        getString(in.gokulsweets.mobile.core.R.string.workspace_staff_description),
                        WorkspaceStyle.STAFF);
        WorkspaceStyle.add(content, loginBanner, 0);
        workspaceHeading = WorkspaceStyle.text(this, "Gokul Staff", 25, WorkspaceStyle.STAFF, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) workspaceHeading.setAccessibilityHeading(true);
        WorkspaceStyle.add(content, workspaceHeading, 0);
        loginPanel = WorkspaceStyle.surface(this, android.graphics.Color.WHITE, 20);
        WorkspaceStyle.add(content, loginPanel, 16);
        WorkspaceStyle.add(
                loginPanel,
                WorkspaceStyle.text(
                        this,
                        getString(in.gokulsweets.mobile.core.R.string.workspace_sign_in),
                        22,
                        WorkspaceStyle.INK,
                        true),
                0);
        WorkspaceStyle.add(
                loginPanel,
                WorkspaceStyle.text(
                        this,
                        getString(in.gokulsweets.mobile.core.R.string.workspace_sign_in_help),
                        15,
                        WorkspaceStyle.MUTED,
                        false),
                4);
        Button phoneLogin = new Button(this);
        phoneLogin.setText("Sign in with mobile number");
        WorkspaceStyle.button(phoneLogin, WorkspaceStyle.STAFF, true);
        WorkspaceStyle.add(loginPanel, phoneLogin, 12);
        phoneLogin.setOnClickListener(view -> {
            if (signingIn || !foreground || !vault.read().isEmpty()) return;
            signingIn = true;
            refresh.setEnabled(false);
            in.gokulsweets.mobile.core.PhoneOtpDialog.show(
                    this, "staff", WorkspaceStyle.STAFF, worker,
                    () -> foreground && signingIn && vault.read().isEmpty(),
                    token -> {
                        vault.save(token);
                        password.setText("");
                        status.setTextColor(WorkspaceStyle.MUTED);
                        renderAccess();
                        signingIn = false;
                        registerPush(false);
                            loadQueue();
                    },
                    () -> {
                        signingIn = false;
                        refresh.setEnabled(true);
                    });
        });
        WorkspaceStyle.add(loginPanel, WorkspaceStyle.text(this,
                "Or use your approved device credentials", 14, WorkspaceStyle.MUTED, false), 12);
        username = new EditText(this);
        username.setHint(in.gokulsweets.mobile.core.R.string.workspace_username);
        username.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        username.setSingleLine(true);
        WorkspaceStyle.field(username, WorkspaceStyle.STAFF);
        WorkspaceStyle.add(loginPanel, username, 12);
        password = new EditText(this);
        password.setHint(in.gokulsweets.mobile.core.R.string.workspace_device_password);
        password.setSingleLine(true);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSaveEnabled(false);
        password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        WorkspaceStyle.field(password, WorkspaceStyle.STAFF);
        WorkspaceStyle.add(loginPanel, password, 8);

        refresh = new Button(this);
        refresh.setOnClickListener(
                view -> {
                    if (vault.read().isEmpty()) signIn();
                    else openQueuePage(0, activeSearch);
                });
        WorkspaceStyle.button(refresh, WorkspaceStyle.STAFF, true);
        WorkspaceStyle.add(content, refresh, 12);
        status = new TextView(this);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setText(CREDENTIAL_PROMPT);
        status.setTextColor(WorkspaceStyle.MUTED);
        status.setTextSize(15);
        WorkspaceStyle.add(content, status, 12);
        queueControls = WorkspaceStyle.surface(this, android.graphics.Color.WHITE, 18);
        WorkspaceStyle.add(content, queueControls, 12);
        orderSearch = new EditText(this);
        orderSearch.setHint("Find order number");
        orderSearch.setSingleLine(true);
        orderSearch.setFilters(
                new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(40)});
        orderSearch.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        orderSearch.setOnEditorActionListener(
                (view, action, event) -> {
                    if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH)
                        return false;
                    openQueuePage(0, orderSearch.getText().toString());
                    return true;
                });
        WorkspaceStyle.field(orderSearch, WorkspaceStyle.STAFF);
        WorkspaceStyle.add(queueControls, orderSearch, 0);
        var filterScroll = new android.widget.HorizontalScrollView(this);
        filterScroll.setHorizontalScrollBarEnabled(false);
        queueFilter = new LinearLayout(this);
        filterScroll.addView(queueFilter);
        for (String label : new String[] {"Needs reply", "Preparing", "Ready", "Handled"}) {
            int index = queueFilter.getChildCount();
            var chip = new Button(this);
            chip.setText(label);
            chip.setOnClickListener(
                    view -> {
                        if (deciding) return;
                        filterIndex = index;
                        orderSearch.setText("");
                        renderFilters();
                        openQueuePage(0, "");
                    });
            var params = new LinearLayout.LayoutParams(-2, -2);
            params.rightMargin = WorkspaceStyle.dp(this, 4);
            queueFilter.addView(chip, params);
        }
        WorkspaceStyle.add(queueControls, filterScroll, 6);
        renderFilters();
        action(
                queueControls,
                "Search orders",
                () -> openQueuePage(0, orderSearch.getText().toString()));
        action(
                queueControls,
                "Clear search",
                () -> {
                    orderSearch.setText("");
                    openQueuePage(0, "");
                });
        rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        content.addView(rows);
        pageControls = new LinearLayout(this);
        pageControls.setOrientation(LinearLayout.VERTICAL);
        pageControls.setVisibility(View.GONE);
        content.addView(pageControls);
        pageSummary = new TextView(this);
        pageControls.addView(pageSummary);
        previousPage =
                action(
                        pageControls,
                        "Previous orders",
                        () -> openQueuePage(queuePage - 1, activeSearch));
        nextPage =
                action(
                        pageControls,
                        "Next orders",
                        () -> openQueuePage(queuePage + 1, activeSearch));
        pickupRows = new LinearLayout(this);
        pickupRows.setOrientation(LinearLayout.VERTICAL);
        content.addView(pickupRows);
        settings = WorkspaceStyle.surface(this, android.graphics.Color.WHITE, 18);
        WorkspaceStyle.add(content, settings, 8);
        WorkspaceStyle.add(
                settings, WorkspaceStyle.text(this, "Profile", 24, WorkspaceStyle.INK, true), 0);
        action(
                settings,
                "Enable staff alerts",
                () -> {
                    if (android.os.Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                                    != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(
                                new String[] {android.Manifest.permission.POST_NOTIFICATIONS}, 10);
                    } else {
                        registerPush(true);
                    }
                });
        action(settings, "Send test alert", () -> pushAction("push/test", "POST"));
        action(
                settings,
                "Check alert health",
                () -> pushAction("push", "GET"));
        installLink = action(content, "App installation & updates", this::openCatalogue);
        action(settings, "App installation & updates", this::openCatalogue);
        action(
                settings,
                "Sign out",
                () ->
                        new AlertDialog.Builder(this)
                                .setTitle("Sign out of this device?")
                                .setMessage("A supervisor must approve this device again.")
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Sign out", (dialog, which) -> signOut())
                                .show());

        for (int index = 0; index < settings.getChildCount(); index++) {
            if (settings.getChildAt(index) instanceof Button row)
                WorkspaceStyle.setting(row, WorkspaceStyle.STAFF);
        }

        navigation = new LinearLayout(this);
        WorkspaceStyle.navigation(navigation);
        for (String name : new String[] {"Orders", "Pickups", "Profile"}) {
            int index = navigation.getChildCount();
            var button = new Button(this);
            button.setText(name);
            button.setOnClickListener(
                    view -> {
                        tab = index;
                        scroll.scrollTo(0, 0);
                        renderAccess();
                        if (tab == 1) loadQueue();
                    });
            navigation.addView(button, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        root.addView(navigation);
        setContentView(root);
        renderAccess();
    }

    private void openCatalogue() {
        startActivity(
                new android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        Uri.parse(in.gokulsweets.mobile.core.BuildConfig.APP_CATALOGUE)));
    }

    private void signIn() {
        if (signingIn || !foreground) return;
        String name = username.getText().toString().trim();
        String secret = password.getText().toString().trim();
        if (name.isEmpty() || secret.isEmpty()) {
            EditText missing = name.isEmpty() ? username : password;
            missing.requestFocus();
            missing.setError(name.isEmpty() ? "Enter your username" : "Enter your device password");
            return;
        }
        status.setTextColor(WorkspaceStyle.MUTED);
        signingIn = true;
        refresh.setEnabled(false);
        status.setText("Signing in…");
        worker.execute(
                () -> {
                    String session = "";
                    String feedback = "Could not sign in. Check your connection and retry.";
                    try {
                        session = PrivateApi.signIn("staff", name, secret, vault.installationId());
                    } catch (PrivateApi.Rejected rejected) {
                        feedback = PrivateApi.signInFeedback(rejected.status);
                    } catch (Exception ignored) {
                        // Credentials and session responses stay out of logs.
                    }
                    String token = session;
                    String message = feedback;
                    runOnUiThread(
                            () -> {
                                signingIn = false;
                                refresh.setEnabled(true);
                                if (isDestroyed() || !foreground) return;
                                if (token.isEmpty()) {
                                    status.setTextColor(WorkspaceStyle.STAFF);
                                    status.setText(message);
                                    status.post(() -> status.requestRectangleOnScreen(
                                            new android.graphics.Rect(0, 0, status.getWidth(), status.getHeight())));
                                    return;
                                }
                                vault.save(token);
                                status.setTextColor(WorkspaceStyle.MUTED);
                                password.setText("");
                                ((android.view.inputmethod.InputMethodManager)
                                                getSystemService(INPUT_METHOD_SERVICE))
                                        .hideSoftInputFromWindow(password.getWindowToken(), 0);
                                renderAccess();
                                registerPush(false);
                                loadQueue();
                            });
                });
    }

    private void renderAccess() {
        boolean signedIn = !vault.read().isEmpty();
        loginPanel.setVisibility(signedIn ? View.GONE : View.VISIBLE);
        loginBanner.setVisibility(signedIn ? View.GONE : View.VISIBLE);
        workspaceHeading.setVisibility(signedIn ? View.VISIBLE : View.GONE);
        queueControls.setVisibility(signedIn && tab == 0 ? View.VISIBLE : View.GONE);
        rows.setVisibility(signedIn && tab == 0 ? View.VISIBLE : View.GONE);
        pickupRows.setVisibility(signedIn && tab == 1 ? View.VISIBLE : View.GONE);
        navigation.setVisibility(signedIn ? View.VISIBLE : View.GONE);
        pageControls.setVisibility(
                signedIn && tab == 0 && (queuePage > 0 || queueCursors.containsKey(queuePage + 1))
                        ? View.VISIBLE
                        : View.GONE);
        installLink.setVisibility(signedIn ? View.GONE : View.VISIBLE);
        refresh.setText(
                signedIn
                        ? "Refresh queue"
                        : getString(in.gokulsweets.mobile.core.R.string.workspace_sign_in));
        WorkspaceStyle.button(refresh, WorkspaceStyle.STAFF, !signedIn);
        refresh.setVisibility(!signedIn || tab == 0 ? View.VISIBLE : View.GONE);
        settings.setVisibility(signedIn && tab == 2 ? View.VISIBLE : View.GONE);
        for (int i = 0; i < navigation.getChildCount(); i++) {
            var button = (Button) navigation.getChildAt(i);
            button.setSelected(i == tab);
            WorkspaceStyle.tab(button, WorkspaceStyle.STAFF, TAB_ICONS[i], i == tab);
        }
    }

    private void renderFilters() {
        for (int i = 0; i < queueFilter.getChildCount(); i++) {
            var chip = (Button) queueFilter.getChildAt(i);
            chip.setSelected(filterIndex == i);
            WorkspaceStyle.button(chip, WorkspaceStyle.STAFF, filterIndex == i);
            chip.setTextSize(13);
            chip.setMinHeight(WorkspaceStyle.dp(this, 48));
        }
    }

    private void openQueuePage(int page, String search) {
        if (deciding || vault.read().isEmpty()) return;
        cancelRequest();
        queuePage = Math.max(0, page);
        if (queuePage == 0) queueCursors.clear();
        activeSearch = search.trim();
        queueFilter.setVisibility(activeSearch.isEmpty() ? View.VISIBLE : View.GONE);
        clearQueueRows();
        pageControls.setVisibility(View.GONE);
        ((android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE))
                .hideSoftInputFromWindow(orderSearch.getWindowToken(), 0);
        loadQueue();
    }

    private void loadQueue() {
        if (deciding || activeRequest != null) return;
        String token = vault.read();
        if (!token.matches("[A-Za-z0-9_-]{43}")) {
            status.setText("Enter a valid staff device credential.");
            return;
        }
        int requestedPage = queuePage;
        String revision = queueCursors.getOrDefault(requestedPage, "");
        String search = activeSearch;
        String scope = search.isEmpty() ? queueScopes[filterIndex] : "all";
        QueueRequest request = new QueueRequest();
        activeRequest = request;
        refresh.setEnabled(false);
        if (rows.getChildCount() == 0) status.setText("Checking your assigned branch…");
        request.setTask(
                worker.submit(
                        () -> {
                            JSONObject result = null;
                            String failure =
                                    "Could not refresh the queue. Check your connection and retry.";
                            try {
                                result =
                                        fetchQueue(
                                                token,
                                                requestedPage,
                                                search,
                                                revision,
                                                scope,
                                                request);
                            } catch (QueueUnavailable error) {
                                failure = error.getMessage();
                            } catch (IOException | JSONException ignored) {
                                // The credential and response are deliberately excluded from logs.
                            }
                            if (result != null
                                    && System.currentTimeMillis() - lastCompatibilityCheck
                                            > 300_000) {
                                lastCompatibilityCheck = System.currentTimeMillis();
                                try {
                                    updateAvailable =
                                            in.gokulsweets.mobile.core.AndroidUpdates
                                                    .updateAvailable(BuildConfig.VERSION_CODE);
                                } catch (Exception ignored) {
                                    /* The queue remains available during an update check. */
                                }
                            }
                            org.json.JSONArray tripRows = null;
                            if (result != null) {
                                try {
                                    tripRows =
                                            PrivateApi.request(
                                                            "staff/trips", "GET", token, null, null)
                                                    .optJSONArray("trips");
                                } catch (PrivateApi.Rejected rejected) {
                                    if (rejected.status == 401) {
                                        result = null;
                                        failure = SESSION_EXPIRED;
                                    }
                                } catch (Exception ignored) {
                                    /* Compatibility with older API. */
                                }
                            }
                            JSONObject queue = result;
                            final org.json.JSONArray pickupTrips = tripRows;
                            String message = failure;
                            runOnUiThread(
                                    () -> {
                                        if (request != activeRequest || isDestroyed()) return;
                                        activeRequest = null;
                                        refresh.setEnabled(true);
                                        if (queue == null) {
                                            clearQueueRows();
                                            if (SESSION_EXPIRED.equals(message)) expireSession();
                                            status.setText(message);
                                            return;
                                        }
                                        boolean signedIn = token.equals(vault.read());
                                        if (!signedIn) {
                                            vault.save(token);
                                            renderAccess();
                                            registerPush(false);
                                        }
                                        StaffNotifications.clearResolved(this, queue.optJSONArray("resolvedNotificationIds"));
                                        String snapshot =
                                                queue + "\n" + pickupTrips + "\n" + updateAvailable;
                                        if (!snapshot.equals(renderedQueue)) {
                                            if (showQueue(queue)) {
                                                showPickupTrips(pickupTrips);
                                                if (updateAvailable)
                                                    status.append(
                                                            "\n"
                                                                    + "A newer Gokul Staff build is"
                                                                    + " available.");
                                                renderedQueue = snapshot;
                                            }
                                        }
                                    });
                        }));
    }

    private JSONObject fetchQueue(
            String token,
            int page,
            String search,
            String revision,
            String scope,
            QueueRequest request)
            throws IOException, JSONException {
        URL endpoint =
                new URL(
                        in.gokulsweets.mobile.core.BuildConfig.API_ORIGIN
                                + "/api/mobile/v1/staff/order-acceptance?page="
                                + page
                                + "&query="
                                + Uri.encode(search)
                                + "&revision="
                                + Uri.encode(revision)
                                + "&scope="
                                + scope);
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection();
        try {
            request.attach(connection);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(5_000);
            connection.setReadTimeout(5_000);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("Accept", "application/json");
            request.checkActive();
            int code = connection.getResponseCode();
            if (code == 401 || code == 403) {
                throw new QueueUnavailable(SESSION_EXPIRED);
            }
            if (code == 404) throw new QueueUnavailable("The native queue is unavailable in DEV.");
            if (code != 200) throw new IOException("Queue unavailable");
            try (InputStream stream = connection.getInputStream()) {
                ByteArrayOutputStream body = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int count; (count = stream.read(buffer)) != -1; ) {
                    request.checkActive();
                    if (body.size() + count > 128 * 1024) throw new IOException("Queue too large");
                    body.write(buffer, 0, count);
                }
                return new JSONObject(new String(body.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            request.release(connection);
        }
    }

    private void clearQueueRows() {
        rows.removeAllViews();
        renderedQueue = null;
    }

    private boolean showQueue(JSONObject queue) {
        clearQueueRows();
        try {
            long branch = queue.getLong("branchId");
            JSONArray items = queue.getJSONArray("orders");
            JSONObject summaries = queue.optJSONObject("summaries");
            queuePage = queue.optInt("page", 0);
            String nextCursor = queue.isNull("revision") ? "" : queue.optString("revision", "");
            if (nextCursor.isEmpty()) queueCursors.remove(queuePage + 1);
            else queueCursors.put(queuePage + 1, nextCursor);
            long total = queue.optLong("total", items.length());
            status.setText(
                    items.length() == 0
                            ? (activeSearch.isEmpty()
                                    ? "No orders in this view."
                                    : "No orders match that number.")
                            : "Branch " + branch + " · " + total + " orders");
            if (queue.optBoolean("restarted"))
                status.append("\nOrders changed. Back to the first page.");
            pageSummary.setText("Page " + (queuePage + 1) + " · " + total + " orders");
            pageControls.setVisibility(
                    tab == 0 && (queuePage > 0 || !nextCursor.isEmpty())
                            ? View.VISIBLE
                            : View.GONE);
            previousPage.setEnabled(queuePage > 0);
            nextPage.setEnabled(!nextCursor.isEmpty());
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                String order = item.getString("orderNumber");
                String state = item.getString("state");
                String deadline =
                        OffsetDateTime.parse(item.getString("deadline")).format(BUSINESS_TIME);
                var card = WorkspaceStyle.surface(this, android.graphics.Color.WHITE, 14);
                int inset = WorkspaceStyle.dp(this, 12);
                card.setPadding(inset, inset, inset, inset);
                WorkspaceStyle.add(rows, card, 6);
                var line = new LinearLayout(this);
                line.setGravity(android.view.Gravity.CENTER_VERTICAL);
                card.addView(line);
                var heading = WorkspaceStyle.text(this, order, 18, WorkspaceStyle.INK, true);
                line.addView(heading, new LinearLayout.LayoutParams(0, -2, 1f));
                String label =
                        "PENDING".equals(state)
                                ? "Reply by " + deadline
                                : state.toLowerCase(java.util.Locale.ENGLISH).replace('_', ' ');
                line.addView(WorkspaceStyle.text(this, label, 13, WorkspaceStyle.STAFF, true));
                JSONObject summary = summaries == null ? null : summaries.optJSONObject(order);
                if (summary != null) {
                    String type =
                            "DELIVERY".equals(summary.optString("fulfillment"))
                                    ? "Delivery"
                                    : "Store pickup";
                    WorkspaceStyle.add(
                            card,
                            WorkspaceStyle.text(
                                    this,
                                    type
                                            + " · "
                                            + summary.optLong("items")
                                            + " items · ₹"
                                            + summary.optString("total"),
                                    13,
                                    WorkspaceStyle.MUTED,
                                    false),
                            4);
                }
                card.setOnClickListener(view -> showOrderDetail(order, state));
                card.setFocusable(true);
                var previous = attempts.get(order);
                if ("PENDING".equals(state) && previous != null)
                    action(
                            card,
                            "Check or retry " + order,
                            () -> submit(order, previous.action(), previous.reason()));
                else if (!"PENDING".equals(state)) attempts.remove(order);
            }
            return true;
        } catch (JSONException | java.time.DateTimeException invalid) {
            clearQueueRows();
            status.setText("The queue response was incomplete. Refresh to try again.");
            return false;
        }
    }

    private void showOrderDetail(String order, String state) {
        String token = vault.read();
        if (token.isEmpty()) return;
        worker.execute(
                () -> {
                    JSONObject result = null;
                    try {
                        result =
                                PrivateApi.request(
                                        "staff/order-acceptance/" + Uri.encode(order) + "/details",
                                        "GET",
                                        token,
                                        null,
                                        null);
                    } catch (Exception ignored) {
                        /* Retry from the queue. */
                    }
                    JSONObject detail = result;
                    runOnUiThread(
                            () -> {
                                if (isDestroyed()
                                        || !foreground
                                        || !token.equals(vault.read())
                                        || tab != 0) return;
                                if (detail == null) {
                                    android.widget.Toast.makeText(
                                                    this,
                                                    "Order details unavailable. Retry from the queue.",
                                                    android.widget.Toast.LENGTH_SHORT)
                                            .show();
                                    return;
                                }
                                var sheet = detailScreen("Order details");
                                WorkspaceStyle.add(
                                        sheet.content(),
                                        WorkspaceStyle.text(
                                                this, order, 32, WorkspaceStyle.INK, true),
                                        4);
                                WorkspaceStyle.add(
                                        sheet.content(),
                                        WorkspaceStyle.text(
                                                this,
                                                (detail.optBoolean("paid")
                                                                ? "Paid"
                                                                : "Payment unavailable")
                                                        + " · "
                                                        + ("DELIVERY"
                                                                        .equals(
                                                                                detail.optString(
                                                                                        "fulfillment"))
                                                                ? "Delivery"
                                                                : "Store pickup")
                                                        + " · ₹"
                                                        + detail.optString("total"),
                                                16,
                                                WorkspaceStyle.MUTED,
                                                false),
                                        4);
                                if (!detail.isNull("prepareBy") || !detail.isNull("window")) {
                                    var timing =
                                            WorkspaceStyle.surface(
                                                    this, android.graphics.Color.WHITE, 16);
                                    WorkspaceStyle.add(sheet.content(), timing, 14);
                                    if (!detail.isNull("prepareBy"))
                                        WorkspaceStyle.add(
                                                timing,
                                                WorkspaceStyle.text(
                                                        this,
                                                        "Prepare by "
                                                                + detail.optString("prepareBy")
                                                                + " IST",
                                                        17,
                                                        WorkspaceStyle.INK,
                                                        true),
                                                0);
                                    if (!detail.isNull("window"))
                                        WorkspaceStyle.add(
                                                timing,
                                                WorkspaceStyle.text(
                                                        this,
                                                        "Customer window "
                                                                + detail.optString("window")
                                                                + " IST",
                                                        15,
                                                        WorkspaceStyle.MUTED,
                                                        false),
                                                4);
                                }
                                WorkspaceStyle.add(
                                        sheet.content(),
                                        WorkspaceStyle.text(
                                                this, "Items", 23, WorkspaceStyle.INK, true),
                                        18);
                                var items = detail.optJSONArray("items");
                                if (items != null)
                                    for (int i = 0; i < items.length(); i++) {
                                        var item = items.optJSONObject(i);
                                        if (item == null) continue;
                                        var row =
                                                WorkspaceStyle.surface(
                                                        this, android.graphics.Color.WHITE, 14);
                                        WorkspaceStyle.add(sheet.content(), row, 5);
                                        WorkspaceStyle.add(
                                                row,
                                                WorkspaceStyle.text(
                                                        this,
                                                        item.optInt("quantity")
                                                                + " × "
                                                                + item.optString("name"),
                                                        17,
                                                        WorkspaceStyle.INK,
                                                        true),
                                                0);
                                    }
                                if ("PENDING".equals(state) && !attempts.containsKey(order)) {
                                    footerAction(
                                            sheet.footer(),
                                            "Decline",
                                            false,
                                            () -> {
                                                sheet.dialog().dismiss();
                                                confirmDecline(order);
                                            });
                                    footerAction(
                                            sheet.footer(),
                                            "Accept order",
                                            true,
                                            () -> {
                                                sheet.dialog().dismiss();
                                                submit(order, "ACCEPT", "");
                                            });
                                }
                            });
                });
    }

    private record DetailScreen(
            android.app.Dialog dialog, LinearLayout content, LinearLayout footer) {}

    private DetailScreen detailScreen(String title) {
        if (handover != null) handover.dismiss();
        var dialog = new android.app.Dialog(this, android.R.style.Theme_Material_Light_NoActionBar);
        dialog.getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        var root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(WorkspaceStyle.PAPER);
        root.setFitsSystemWindows(true);
        var heading = WorkspaceStyle.text(this, title, 22, WorkspaceStyle.STAFF, true);
        var header = new LinearLayout(this);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        var back = new Button(this);
        back.setText("‹");
        back.setContentDescription("Back");
        WorkspaceStyle.button(back, WorkspaceStyle.STAFF, false);
        back.setOnClickListener(view -> dialog.dismiss());
        int inset = WorkspaceStyle.dp(this, 14);
        header.setPadding(inset, inset, inset, 0);
        header.addView(back, new LinearLayout.LayoutParams(WorkspaceStyle.dp(this, 52), -2));
        var headerParams = new LinearLayout.LayoutParams(-1, -2);
        headerParams.leftMargin = inset;
        header.addView(heading, headerParams);
        root.addView(header);
        var scroll = new ScrollView(this);
        var content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(inset, inset, inset, inset);
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        var footer = new LinearLayout(this);
        footer.setPadding(inset, inset, inset, inset);
        root.addView(footer);
        dialog.setContentView(root);
        dialog.show();
        dialog.getWindow().setLayout(-1, -1);
        handover = dialog;
        return new DetailScreen(dialog, content, footer);
    }

    private Button footerAction(
            LinearLayout parent, String text, boolean primary, Runnable action) {
        var button = new Button(this);
        button.setText(text);
        WorkspaceStyle.button(button, WorkspaceStyle.STAFF, primary);
        button.setOnClickListener(view -> action.run());
        var params = new LinearLayout.LayoutParams(0, -2, 1f);
        params.rightMargin = WorkspaceStyle.dp(this, 4);
        parent.addView(button, params);
        return button;
    }

    private void showPickupTrips(JSONArray trips) {
        pickupRows.removeAllViews();
        WorkspaceStyle.add(
                pickupRows, WorkspaceStyle.text(this, "Pickups", 28, WorkspaceStyle.INK, true), 0);
        if (trips == null || trips.length() == 0) {
            WorkspaceStyle.add(
                    pickupRows,
                    WorkspaceStyle.text(
                            this,
                            trips == null
                                    ? "Pickup list unavailable. Reconnect to refresh."
                                    : "No scheduled pickups.",
                            16,
                            WorkspaceStyle.MUTED,
                            false),
                    8);
            return;
        }
        for (int i = 0; i < trips.length(); i++) {
            var trip = trips.optJSONObject(i);
            if (trip == null) continue;
            var stops = trip.optJSONArray("stops");
            if (stops == null || stops.length() == 0) continue;
            var card = WorkspaceStyle.surface(this, android.graphics.Color.WHITE, 18);
            WorkspaceStyle.add(pickupRows, card, 10);
            WorkspaceStyle.add(
                    card,
                    WorkspaceStyle.text(
                            this, trip.optString("rider"), 21, WorkspaceStyle.INK, true),
                    0);
            boolean ready = "ACCEPTED".equals(trip.optString("state"));
            var labels = new java.util.ArrayList<String>();
            for (int j = 0; j < stops.length(); j++) {
                var stop = stops.optJSONObject(j);
                if (stop == null) {
                    ready = false;
                    continue;
                }
                String number = stop.optString("orderNumber");
                String state = stop.optString("state");
                WorkspaceStyle.add(
                        card,
                        WorkspaceStyle.text(
                                this,
                                number
                                        + " · "
                                        + state.toLowerCase(java.util.Locale.ENGLISH)
                                                .replace('_', ' '),
                                15,
                                WorkspaceStyle.INK,
                                false),
                        6);
                ready &= "READY_FOR_DELIVERY".equals(state) && !number.isEmpty();
                labels.add(number);
            }
            if (ready)
                action(
                        card,
                        "Verify handover",
                        () ->
                                verifyHandover(
                                        trip.optString("id"), trip.optString("rider"), labels));
        }
    }

    private void verifyHandover(String trip, String rider, java.util.List<String> labels) {
        String token = vault.read();
        if (token.isEmpty() || handingOver) return;
        var sheet = detailScreen("Pickup verification");
        WorkspaceStyle.add(
                sheet.content(),
                WorkspaceStyle.text(this, "Hand over", 32, WorkspaceStyle.INK, true),
                4);
        var riderCard = WorkspaceStyle.surface(this, android.graphics.Color.WHITE, 16);
        WorkspaceStyle.add(sheet.content(), riderCard, 12);
        WorkspaceStyle.add(
                riderCard, WorkspaceStyle.text(this, rider, 20, WorkspaceStyle.INK, true), 0);
        WorkspaceStyle.add(
                riderCard,
                WorkspaceStyle.text(
                        this,
                        "Assigned rider · " + labels.size() + " orders ready",
                        15,
                        WorkspaceStyle.MUTED,
                        false),
                4);
        WorkspaceStyle.add(
                sheet.content(),
                WorkspaceStyle.text(this, "Match package labels", 22, WorkspaceStyle.INK, true),
                18);
        var checklist = new java.util.ArrayList<android.widget.CheckBox>();
        for (String label : labels) {
            var check = new android.widget.CheckBox(this);
            check.setText(label);
            check.setContentDescription("Matched every package for " + label);
            check.setMinHeight(WorkspaceStyle.dp(this, 48));
            WorkspaceStyle.add(sheet.content(), check, 4);
            checklist.add(check);
        }
        var proof = WorkspaceStyle.text(
                this, "Check each package, then generate the pickup code.", 18, WorkspaceStyle.INK, true);
        WorkspaceStyle.add(sheet.content(), proof, 18);
        var current = sheet.dialog();
        var legacyCode = new EditText(this);
        legacyCode.setHint("Six-digit code from rider (older app)");
        legacyCode.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        legacyCode.setSaveEnabled(false);
        legacyCode.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(6)});
        WorkspaceStyle.field(legacyCode, WorkspaceStyle.STAFF);
        WorkspaceStyle.add(sheet.content(), legacyCode, 12);
        Button legacy = action(sheet.content(), "Confirm using rider's code", () -> {});
        Button confirm = footerAction(sheet.footer(), "Generate pickup code", true, () -> {});
        long[] proofGeneration = {0};
        Runnable update = () -> {
            boolean ready = !handingOver && checklist.stream().allMatch(android.widget.CompoundButton::isChecked);
            confirm.setEnabled(ready);
            legacy.setEnabled(ready);
            legacyCode.setEnabled(!handingOver);
        };
        for (var check : checklist) check.setOnCheckedChangeListener((view, checked) -> {
            proofGeneration[0]++;
            proof.setText("Check each package, then generate the pickup code.");
            update.run();
        });
        update.run();
        legacy.setOnClickListener(view -> {
            if (handingOver || !foreground || !token.equals(vault.read())
                    || !checklist.stream().allMatch(android.widget.CompoundButton::isChecked)) return;
            String entered = legacyCode.getText().toString();
            if (!entered.matches("[0-9]{6}")) {
                legacyCode.setError("Enter the rider's six-digit code.");
                return;
            }
            proofGeneration[0]++;
            proof.setText("Confirming handover…");
            legacyCode.setText("");
            handingOver = true;
            for (var check : checklist) check.setEnabled(false);
            update.run();
            worker.execute(() -> {
                boolean completed = false;
                try {
                    PrivateApi.request("staff/trips/" + trip + "/dispatch", "POST", token,
                            new JSONObject().put("code", entered).put("orderNumbers", new JSONArray(labels)), null);
                    completed = true;
                } catch (Exception ignored) {}
                boolean success = completed;
                runOnUiThread(() -> {
                    handingOver = false;
                    if (isDestroyed() || !foreground || !token.equals(vault.read()) || !current.isShowing()) return;
                    if (success) {
                        current.dismiss();
                        status.setText("Pickup confirmed.");
                        cancelRequest();
                        loadQueue();
                    } else {
                        proof.setText("Pickup not confirmed. Refresh and check the rider code before handing over.");
                        for (var check : checklist) check.setEnabled(true);
                        update.run();
                    }
                });
            });
        });
        confirm.setOnClickListener(view -> {
            if (handingOver || !foreground || !token.equals(vault.read())
                    || !checklist.stream().allMatch(android.widget.CompoundButton::isChecked)) return;
            long generation = ++proofGeneration[0];
            proof.setText("Generating pickup code…");
            handingOver = true;
            for (var check : checklist) check.setEnabled(false);
            update.run();
            worker.execute(() -> {
                String message;
                String issuedCode = "";
                long expires = 0;
                try {
                    var result = PrivateApi.request("staff/trips/" + trip + "/pickup-code",
                            "POST", token, new JSONObject().put("orderNumbers", new JSONArray(labels)), null);
                    issuedCode = result.optString("code", "");
                    expires = java.time.OffsetDateTime.parse(result.getString("expiresAt")).toInstant().toEpochMilli();
                    message = "Code unavailable. If the rider is showing a code, enter it above; otherwise wait for expiry.";
                } catch (Exception error) {
                    message = "Could not generate a pickup code. Refresh the trip before retrying.";
                }
                String result = message;
                String code = issuedCode;
                long deadline = expires;
                runOnUiThread(() -> {
                    handingOver = false;
                    if (isDestroyed() || !foreground || !token.equals(vault.read()) || !current.isShowing()) return;
                    for (var check : checklist) check.setEnabled(true);
                    update.run();
                    if (!code.matches("[0-9]{6}") || deadline <= System.currentTimeMillis()) {
                        proof.setText(result);
                        return;
                    }
                    Runnable countdown = new Runnable() {
                        @Override public void run() {
                            if (!current.isShowing() || !foreground || !token.equals(vault.read())
                                    || proofGeneration[0] != generation) return;
                            long seconds = (deadline - System.currentTimeMillis() + 999) / 1000;
                            if (seconds <= 0) {
                                proof.setText("Pickup code expired. Generate a new code.");
                                return;
                            }
                            proof.setText(code + "\nGive this code to the assigned rider in person. Expires in "
                                    + (seconds / 60) + ":" + String.format(java.util.Locale.ROOT, "%02d", seconds % 60));
                            proof.postDelayed(this, 1000);
                        }
                    };
                    countdown.run();
                });
            });
        });
    }

    private void resetQueue() {
        cancelRequest();
        if (handover != null) handover.dismiss();
        pickupRows.removeAllViews();
        refresh.setEnabled(true);
        clearQueueRows();
        pageControls.setVisibility(View.GONE);
        status.setText(CREDENTIAL_PROMPT);
    }

    private void cancelRequest() {
        QueueRequest request = activeRequest;
        activeRequest = null;
        if (request != null) request.cancel();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (password == null) return;
        resetQueue();
        foreground = false;
        timer.removeCallbacks(poll);
    }

    @Override
    protected void onStart() {
        super.onStart();
        foreground = true;
        timer.post(poll);
        if (!vault.read().isEmpty()) registerPush(false);
    }

    private Button action(LinearLayout parent, String label, Runnable callback) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(view -> callback.run());
        WorkspaceStyle.button(button, WorkspaceStyle.STAFF, label.equals("Accept order"));
        WorkspaceStyle.add(parent, button, 8);
        return button;
    }

    private void confirmDecline(String order) {
        EditText reason = new EditText(this);
        reason.setHint("Reason for the customer");
        WorkspaceStyle.field(reason, WorkspaceStyle.STAFF);
        reason.setFilters(
                new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(240)});
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Decline " + order)
                .setMessage("The customer will receive this reason. A full refund will be requested.")
                .setView(reason)
                .setNegativeButton("Back", null)
                .setPositiveButton("Decline and refund", null)
                .create();
        dialog.show();
        Button decline = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        decline.setEnabled(false);
        reason.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                decline.setEnabled(!s.toString().trim().isEmpty());
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        decline.setOnClickListener(view -> {
            String message = reason.getText().toString().trim();
            if (message.isEmpty() || message.length() > 240) return;
            dialog.dismiss();
            submit(order, "DECLINE", message);
        });
    }

    private void submit(String order, String action, String reason) {
        String token = vault.read();
        if (deciding || !token.matches("[A-Za-z0-9_-]{43}")) return;
        DecisionAttempt attempt =
                attempts.computeIfAbsent(
                        order,
                        ignored ->
                                new DecisionAttempt(action, reason, UUID.randomUUID().toString()));
        renderedQueue = null;
        deciding = true;
        cancelRequest();
        refresh.setEnabled(false);
        String path = "staff/order-acceptance/" + Uri.encode(order);
        worker.execute(
                () -> {
                    String result = null;
                    JSONArray resolvedIds = null;
                    String error = "Response uncertain. Refresh and retry the same decision.";
                    boolean definitiveFailure = false;
                    boolean expired = false;
                    try {
                        JSONObject body =
                                new JSONObject()
                                        .put("action", attempt.action())
                                        .put("reason", attempt.reason());
                        try {
                            var response =
                                    PrivateApi.request(
                                                    path + "/decision",
                                                    "POST",
                                                    token,
                                                    body,
                                                    attempt.id());
                            result = response.getString("state");
                            resolvedIds = response.optJSONArray("resolvedNotificationIds");
                        } catch (PrivateApi.Rejected rejected) {
                            if (rejected.status == 401) {
                                expired = true;
                            } else if (rejected.status < 500
                                    && rejected.status != 408
                                    && rejected.status != 429) {
                                definitiveFailure = true;
                                error =
                                        "Your decision was rejected. Check branch access and the"
                                                + " current order state.";
                            } else {
                                var response = PrivateApi.request(path, "GET", token, null, null);
                                result = response.getString("state");
                                resolvedIds = response.optJSONArray("resolvedNotificationIds");
                            }
                        } catch (Exception uncertain) {
                            var response = PrivateApi.request(path, "GET", token, null, null);
                            var current = response.getString("state");
                            if (!"PENDING".equals(current)) result = current;
                            resolvedIds = response.optJSONArray("resolvedNotificationIds");
                        }
                    } catch (PrivateApi.Rejected rejected) {
                        expired = rejected.status == 401;
                    } catch (Exception ignored) {
                        /* Retain the attempt and its key for reconciliation. */
                    }
                    boolean sessionExpired = expired;
                    String state = result;
                    JSONArray notificationIds = resolvedIds;
                    String feedback = error;
                    boolean rejected = definitiveFailure;
                    runOnUiThread(
                            () -> {
                                deciding = false;
                                if (isDestroyed() || !foreground || !token.equals(vault.read()))
                                    return;
                                if (sessionExpired) {
                                    expireSession();
                                    return;
                                }
                                if (state != null && !"PENDING".equals(state) || rejected)
                                    attempts.remove(order);
                                refresh.setEnabled(true);
                                if (state != null && !"PENDING".equals(state)) {
                                    StaffNotifications.clearResolved(this, notificationIds);
                                    loadQueue();
                                }
                                else {
                                    status.setText(feedback);
                                    if (!rejected) {
                                        clearQueueRows();
                                        action(
                                                rows,
                                                "Check or retry " + order,
                                                () -> submit(order, action, reason));
                                    }
                                }
                            });
                });
    }

    private void expireSession() {
        vault.clear();
        resetQueue();
        attempts.clear();
        queueCursors.clear();
        tab = 0;
        filterIndex = 0;
        renderFilters();
        queuePage = 0;
        activeSearch = "";
        orderSearch.setText("");
        updateAvailable = false;
        renderAccess();
        password.setText("");
        getSystemService(NotificationManager.class).cancelAll();
        status.setText(SESSION_EXPIRED);
    }

    private void signOut() {
        String token = vault.read();
        if (token.matches("[A-Za-z0-9_-]{43}"))
            worker.execute(
                    () -> {
                        try {
                            PrivateApi.request("staff/session", "DELETE", token, null, null);
                        } catch (Exception ignored) {
                            /* Local sign-out is immediate; portal can revoke a lost device. */
                        }
                    });
        vault.clear();
        resetQueue();
        attempts.clear();
        orderSearch.setText("");
        activeSearch = "";
        tab = 0;
        filterIndex = 0;
        renderFilters();
        queuePage = 0;
        queueCursors.clear();
        renderAccess();
        password.setText("");
        status.setText("Signed out on this device. If offline, ask your supervisor to revoke it.");
        getSystemService(NotificationManager.class).cancelAll();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == 10) registerPush(true);
    }

    private void registerPush(boolean report) {
        String token = vault.read();
        if (!token.isEmpty() && !alertsAllowed()) {
            worker.execute(
                    () -> {
                        try {
                            PrivateApi.request("staff/push", "DELETE", token, null, null);
                        } catch (Exception ignored) {
                        }
                    });
        }
        if (token.isEmpty() || FirebaseApp.getApps(this).isEmpty() || !alertsAllowed()) {
            if (report) {
                status.setText(token.isEmpty() ? "Sign in before enabling alerts."
                        : !alertsAllowed() ? "Allow notifications and sound in Android settings."
                        : "Install the current Gokul Staff build to enable alerts.");
            }
            return;
        }
        FirebaseMessaging.getInstance()
                .getToken()
                .addOnSuccessListener(
                        this,
                        provider -> {
                            if (!token.equals(vault.read()) || isDestroyed()) return;
                            worker.execute(
                                    () -> {
                                        try {
                                            PrivateApi.request(
                                                    "staff/push",
                                                    "PUT",
                                                    token,
                                                    new JSONObject()
                                                            .put("platform", "ANDROID")
                                                            .put("token", provider),
                                                    null);
                                            if (report) {
                                                var health = PrivateApi.request(
                                                        "staff/push", "GET", token, null, null);
                                                runOnUiThread(() -> {
                                                    if (token.equals(vault.read()))
                                                        status.setText(alertMessage(health));
                                                });
                                            }
                                        } catch (Exception ignored) {
                                            if (report)
                                                runOnUiThread(
                                                        () -> {
                                                            if (token.equals(vault.read()))
                                                                status.setText(
                                                                        "Could not register alerts."
                                                                                + " Try again.");
                                                        });
                                        }
                                    });
                        })
                .addOnFailureListener(this, error -> {
                    if (report && token.equals(vault.read()))
                        status.setText("Could not register with Firebase. Check your connection and retry.");
                });
    }

    private boolean alertsAllowed() {
        var manager = getSystemService(NotificationManager.class);
        if (!manager.areNotificationsEnabled()) return false;
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) return false;
        for (String id : new String[] {StaffNotifications.ORDERS, StaffNotifications.ESCALATIONS}) {
            var channel = manager.getNotificationChannel(id);
            if (channel == null
                    || channel.getImportance() == NotificationManager.IMPORTANCE_NONE
                    || channel.getSound() == null) return false;
        }
        return true;
    }

    private void pushAction(String path, String method) {
        String token = vault.read();
        if (token.isEmpty()) {
            status.setText("Sign in before checking alerts.");
            return;
        }
        if (!alertsAllowed()) {
            status.setText(
                    "Notifications or sound channels are disabled. Enable both order and escalation"
                            + " sounds in Settings.");
            registerPush(false);
            return;
        }
        worker.execute(
                () -> {
                    String text;
                    try {
                        var health = PrivateApi.request("staff/" + path, method, token, null, null);
                        text = "GET".equals(method) ? alertMessage(health)
                                : "Test queued. Listen for the alert on this phone.";
                    } catch (PrivateApi.Rejected error) {
                        text = switch (error.status) {
                            case 409 -> "Test unavailable. Check alert status to see what needs setup.";
                            case 429 -> "A test was just sent. Wait 30 seconds before trying again.";
                            case 401, 403 -> "Device access expired. Sign in again to use alerts.";
                            default -> "Alert service is temporarily unavailable. Try again shortly.";
                        };
                    } catch (Exception ignored) {
                        text = "Could not reach the alert service. Check the connection and retry.";
                    }
                    String message = text;
                    runOnUiThread(
                            () -> {
                                if (foreground && token.equals(vault.read()))
                                    status.setText(message);
                            });
                });
    }

    private String alertMessage(JSONObject health) {
        if (!health.optBoolean("registered")) return "This phone is not registered. Select Enable staff alerts.";
        if (!health.optBoolean("configured")) return "Alerts are registered on this phone. Ask your supervisor to finish server setup.";
        return switch (health.optString("testState")) {
            case "SENT" -> "The provider accepted the last test. Confirm it arrived on this phone.";
            case "FAILED" -> "The last test failed. Ask your supervisor to check alert delivery.";
            case "PENDING", "PROCESSING" -> "The last test is queued.";
            default -> "Staff alerts are ready. Send a test to check this phone.";
        };
    }

    @Override
    protected void onDestroy() {
        cancelRequest();
        worker.shutdownNow();
        super.onDestroy();
    }

    private static final class QueueUnavailable extends IOException {
        QueueUnavailable(String message) {
            super(message);
        }
    }
}
