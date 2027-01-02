package in.gokulsweets.rider;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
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
import in.gokulsweets.mobile.core.WorkspaceStyle;

import org.json.JSONObject;

import java.util.concurrent.Executors;

/** Displays the approved rider’s own jobs and controls their dispatch eligibility. */
public final class MainActivity extends Activity {
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final java.util.concurrent.ExecutorService worker = Executors.newSingleThreadExecutor();
    private DeviceCredential vault;
    private LinearLayout loginPanel;
    private View loginBanner;
    private TextView workspaceHeading;
    private EditText username;
    private EditText password;
    private boolean signingIn;
    private TextView status;
    private TextView jobs;
    private TextView tripRecovery;
    private android.app.AlertDialog pickupCodeDialog;
    private Button dismissTripRecovery;
    private Button refreshButton;
    private LinearLayout navigation;
    private static final int[] TAB_ICONS = {
        in.gokulsweets.mobile.core.R.drawable.workspace_tab_today,
        in.gokulsweets.mobile.core.R.drawable.workspace_tab_earnings,
        in.gokulsweets.mobile.core.R.drawable.workspace_tab_profile,
    };
    private LinearLayout today;
    private LinearLayout earnings;
    private android.widget.Switch availabilitySwitch;
    private TextView availabilityLabel;
    private TextView availabilityHint;
    private PayoutViews payouts;
    private boolean availabilityKnown;
    private boolean gpsReady;
    private boolean switchingOnline;
    private int selectedTab;
    private long lastPayoutLoad;
    private Button installLink;
    private LinearLayout shiftControls;
    private String confirmedShift = "";
    private LinearLayout settings;
    private long sessionGeneration;
    private TextView alertHealth;
    private TextView locationHealth;

    private final java.util.List<OfferControls> offerControls = new java.util.ArrayList<>();

    private record OfferControls(
            long expiresAt, TextView deadline, Button accept, Button decline) {}

    private final Runnable countdown =
            new Runnable() {
                @Override
                public void run() {
                    if (!foreground) return;
                    for (OfferControls offer : offerControls) updateOfferControls(offer);
                    timer.postDelayed(this, 1_000);
                }
            };
    private LinearLayout tripCards;
    private Button findAvailable;

    private boolean busy;
    private boolean foreground;
    private boolean onShift;
    private static final String TRIP_UPDATE_PENDING = "trip_update_pending";
    private static final String UNCONFIRMED_TRIP =
            "Trip update unconfirmed. Check the current trip before trying again.";
    private static final String PENDING_SHIFT_STOP = "pending_shift_stop";
    private String pendingShiftStop;
    private int shiftStopRevision;
    private long tripServerTimeMillis;
    private long tripResponseElapsedMillis;
    private long lastPushSync;
    private long lastUpdateCheck;
    private boolean updateAvailable;
    private int revision;
    private final Runnable poll =
            new Runnable() {
                @Override
                public void run() {
                    if (!foreground) return;
                    if (!vault.read().isEmpty()) refresh(onShift ? "HEARTBEAT" : null);
                    timer.postDelayed(this, 8_000);
                }
            };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        vault = new DeviceCredential(this);
        if (!vault.read().isEmpty()) {
            pendingShiftStop = getPreferences(MODE_PRIVATE).getString(PENDING_SHIFT_STOP, null);
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        var root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(WorkspaceStyle.PAPER);
        var scroll = new ScrollView(this);
        var content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        root.setOnApplyWindowInsetsListener(
                (view, insets) -> {
                    if (android.os.Build.VERSION.SDK_INT >= 30) {
                        var safe =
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
                        getString(in.gokulsweets.mobile.core.R.string.workspace_rider_title),
                        getString(in.gokulsweets.mobile.core.R.string.workspace_rider_description),
                        WorkspaceStyle.RIDER);
        WorkspaceStyle.add(content, loginBanner, 0);
        workspaceHeading = WorkspaceStyle.text(this, "Gokul Rider", 25, WorkspaceStyle.RIDER, true);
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
        WorkspaceStyle.button(phoneLogin, WorkspaceStyle.RIDER, true);
        WorkspaceStyle.add(loginPanel, phoneLogin, 12);
        phoneLogin.setOnClickListener(
                view -> {
                    if (signingIn || !foreground || !vault.read().isEmpty()) return;
                    signingIn = true;
                    refreshButton.setEnabled(false);
                    in.gokulsweets.mobile.core.PhoneOtpDialog.show(
                            this,
                            "rider",
                            WorkspaceStyle.RIDER,
                            worker,
                            () -> foreground && signingIn && vault.read().isEmpty(),
                            token -> {
                                vault.save(token);
                                password.setText("");
                                status.setTextColor(WorkspaceStyle.MUTED);
                                renderAccess();
                                signingIn = false;
                                refresh(null);
                            },
                            () -> {
                                signingIn = false;
                                refreshButton.setEnabled(true);
                            });
                });
        WorkspaceStyle.add(
                loginPanel,
                WorkspaceStyle.text(
                        this,
                        "Or use your approved device credentials",
                        14,
                        WorkspaceStyle.MUTED,
                        false),
                12);
        username = new EditText(this);
        username.setHint(in.gokulsweets.mobile.core.R.string.workspace_username);
        username.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        username.setSingleLine(true);
        WorkspaceStyle.field(username, WorkspaceStyle.RIDER);
        WorkspaceStyle.add(loginPanel, username, 12);
        password = new EditText(this);
        password.setHint(in.gokulsweets.mobile.core.R.string.workspace_device_password);
        password.setSingleLine(true);
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setSaveEnabled(false);
        password.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        WorkspaceStyle.field(password, WorkspaceStyle.RIDER);
        WorkspaceStyle.add(loginPanel, password, 8);

        refreshButton =
                action(
                        content,
                        "Sign in",
                        () -> {
                            if (vault.read().isEmpty()) signIn();
                            else refresh(null);
                        });
        status = new TextView(this);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setText("Enter the username and device password from your branch supervisor.");
        status.setTextColor(WorkspaceStyle.MUTED);
        status.setTextSize(15);
        WorkspaceStyle.add(content, status, 12);
        today = new LinearLayout(this);
        today.setOrientation(LinearLayout.VERTICAL);
        content.addView(today, content.indexOfChild(refreshButton));
        shiftControls = WorkspaceStyle.surface(this, android.graphics.Color.WHITE, 18);
        WorkspaceStyle.add(today, shiftControls, 10);
        availabilitySwitch = new android.widget.Switch(this);
        availabilitySwitch.setContentDescription("Receive new offers");
        int[][] switchStates = {{android.R.attr.state_checked}, {}};
        availabilitySwitch.setThumbTintList(
                new android.content.res.ColorStateList(
                        switchStates, new int[] {WorkspaceStyle.RIDER, 0xff6b756e}));
        availabilitySwitch.setTrackTintList(
                new android.content.res.ColorStateList(
                        switchStates, new int[] {0xffa9cfbd, 0xffd9e2dc}));
        availabilitySwitch.setMinHeight(WorkspaceStyle.dp(this, 48));
        availabilitySwitch.setOnClickListener(
                view -> {
                    if (onShift) {
                        requestShiftStop("PAUSED");
                    } else if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                            != PackageManager.PERMISSION_GRANTED) {
                        enableLocation();
                    } else if (!getSystemService(LocationManager.class)
                            .isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                        status.setText("Turn on GPS before going online.");
                    } else {
                        refresh("ACTIVE");
                    }
                    renderAvailability();
                });
        var availabilityRow = new LinearLayout(this);
        availabilityRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        var availabilityCopy = new LinearLayout(this);
        availabilityCopy.setOrientation(LinearLayout.VERTICAL);
        availabilityLabel = WorkspaceStyle.text(this, "", 19, WorkspaceStyle.INK, true);
        availabilityLabel.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        availabilityCopy.addView(availabilityLabel);
        availabilityHint = WorkspaceStyle.text(this, "", 14, WorkspaceStyle.MUTED, false);
        WorkspaceStyle.add(availabilityCopy, availabilityHint, 4);
        availabilityRow.addView(availabilityCopy, new LinearLayout.LayoutParams(0, -2, 1f));
        availabilityRow.addView(availabilitySwitch);
        shiftControls.addView(availabilityRow);
        locationHealth = WorkspaceStyle.text(this, "", 14, WorkspaceStyle.MUTED, false);
        shiftControls.addView(locationHealth);
        var earningsHero = new LinearLayout(this);
        earningsHero.setOrientation(LinearLayout.VERTICAL);
        today.addView(earningsHero);
        tripRecovery = new TextView(this);
        tripRecovery.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if (!vault.read().isEmpty()
                && getPreferences(MODE_PRIVATE).getBoolean(TRIP_UPDATE_PENDING, false)) {
            tripRecovery.setText(UNCONFIRMED_TRIP);
        }
        today.addView(tripRecovery);
        dismissTripRecovery =
                action(
                        today,
                        "Dismiss trip update",
                        () -> {
                            markTripUpdatePending(false);
                            tripRecovery.setText("");
                            dismissTripRecovery.setVisibility(View.GONE);
                        });
        dismissTripRecovery.setVisibility(View.GONE);
        jobs = new TextView(this);
        today.addView(jobs);
        tripCards = new LinearLayout(this);
        tripCards.setOrientation(LinearLayout.VERTICAL);
        today.addView(tripCards);
        findAvailable =
                action(
                        today,
                        "Find available deliveries",
                        () -> {
                            if (busy || !onShift || !gpsReady || pendingShiftStop != null) return;
                            findAvailable.setEnabled(false);
                            tripAction(vault.read(), "rider/trips/find-available", null);
                        });
        action(today, "Refresh trips", () -> refresh(null));

        earnings = new LinearLayout(this);
        earnings.setOrientation(LinearLayout.VERTICAL);
        content.addView(earnings);
        settings = WorkspaceStyle.surface(this, android.graphics.Color.WHITE, 18);
        WorkspaceStyle.add(content, settings, 8);
        WorkspaceStyle.add(
                settings, WorkspaceStyle.text(this, "Profile", 24, WorkspaceStyle.INK, true), 0);
        payouts = new PayoutViews(this, worker, vault::read, earningsHero, earnings, settings);
        action(settings, "Enable location for matching", this::enableLocation);
        action(settings, "Enable delivery alerts", this::enableAlerts);
        alertHealth = new TextView(this);
        alertHealth.setText("Delivery alerts: check registration after signing in.");
        alertHealth.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        settings.addView(alertHealth);
        installLink = action(content, "App installation & updates", this::openCatalogue);
        action(settings, "App installation & updates", this::openCatalogue);
        action(
                settings,
                "Sign out",
                () ->
                        new android.app.AlertDialog.Builder(this)
                                .setTitle("Sign out of this device?")
                                .setMessage(
                                        "Location sharing stops on this phone. A supervisor must"
                                                + " approve this device again.")
                                .setNegativeButton("Cancel", null)
                                .setPositiveButton("Sign out", (dialog, which) -> signOut())
                                .show());

        for (int index = 0; index < settings.getChildCount(); index++) {
            if (settings.getChildAt(index) instanceof Button row)
                WorkspaceStyle.setting(row, WorkspaceStyle.RIDER);
        }

        navigation = new LinearLayout(this);
        WorkspaceStyle.navigation(navigation);
        for (String name : new String[] {"Today", "Earnings", "Profile"}) {
            int index = navigation.getChildCount();
            var tab = new Button(this);
            tab.setText(name);
            WorkspaceStyle.button(tab, WorkspaceStyle.RIDER, false);
            tab.setOnClickListener(
                    view -> {
                        selectedTab = index;
                        scroll.scrollTo(0, 0);
                        renderAccess();
                        if (index != 0) payouts.refresh();
                    });
            navigation.addView(tab, new LinearLayout.LayoutParams(0, -2, 1f));
        }
        renderAccess();
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        root.addView(navigation);
        setContentView(root);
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
        refreshButton.setEnabled(false);
        status.setText("Signing in…");
        worker.execute(
                () -> {
                    String session = "";
                    String feedback = "Could not sign in. Check your connection and retry.";
                    try {
                        session = PrivateApi.signIn("rider", name, secret, vault.installationId());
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
                                refreshButton.setEnabled(true);
                                if (isDestroyed() || !foreground) return;
                                if (token.isEmpty()) {
                                    status.setTextColor(WorkspaceStyle.STAFF);
                                    status.setText(message);
                                    status.post(
                                            () ->
                                                    status.requestRectangleOnScreen(
                                                            new android.graphics.Rect(
                                                                    0,
                                                                    0,
                                                                    status.getWidth(),
                                                                    status.getHeight())));
                                    return;
                                }
                                vault.save(token);
                                status.setTextColor(WorkspaceStyle.MUTED);
                                password.setText("");
                                ((android.view.inputmethod.InputMethodManager)
                                                getSystemService(INPUT_METHOD_SERVICE))
                                        .hideSoftInputFromWindow(password.getWindowToken(), 0);
                                renderAccess();

                                refresh(null);
                            });
                });
    }

    private void renderAccess() {
        boolean signedIn = !vault.read().isEmpty();
        loginPanel.setVisibility(signedIn ? View.GONE : View.VISIBLE);
        loginBanner.setVisibility(signedIn ? View.GONE : View.VISIBLE);
        workspaceHeading.setVisibility(signedIn ? View.VISIBLE : View.GONE);
        installLink.setVisibility(signedIn ? View.GONE : View.VISIBLE);
        refreshButton.setText(
                signedIn
                        ? "Refresh trips"
                        : getString(in.gokulsweets.mobile.core.R.string.workspace_sign_in));
        today.setVisibility(signedIn && selectedTab == 0 ? View.VISIBLE : View.GONE);
        earnings.setVisibility(signedIn && selectedTab == 1 ? View.VISIBLE : View.GONE);
        settings.setVisibility(signedIn && selectedTab == 2 ? View.VISIBLE : View.GONE);
        navigation.setVisibility(signedIn ? View.VISIBLE : View.GONE);
        refreshButton.setVisibility(signedIn ? View.GONE : View.VISIBLE);
        for (int i = 0; i < navigation.getChildCount(); i++) {
            var tab = (Button) navigation.getChildAt(i);
            tab.setSelected(selectedTab == i);
            WorkspaceStyle.tab(tab, WorkspaceStyle.RIDER, TAB_ICONS[i], selectedTab == i);
        }
        renderAvailability();
    }

    private void renderAvailability() {
        boolean pausing = pendingShiftStop != null;
        availabilitySwitch.setChecked(!pausing && (onShift || switchingOnline));
        availabilitySwitch.setEnabled(!switchingOnline && !pausing && (!busy || onShift));
        String text;
        if (pausing) text = "Going offline…";
        else if (switchingOnline) text = "Going online…";
        else if (!availabilityKnown || "STALE".equals(confirmedShift)) text = "Checking connection";
        else if (onShift && gpsReady) text = "Online";
        else if (onShift) text = "Waiting for GPS";
        else text = "Offline";
        availabilityLabel.setText(text);
        if (findAvailable != null)
            findAvailable.setEnabled(
                    !busy
                            && availabilityKnown
                            && onShift
                            && gpsReady
                            && !pausing
                            && !getPreferences(MODE_PRIVATE)
                                    .getBoolean(TRIP_UPDATE_PENDING, false));
        availabilityHint.setText(
                "Online".equals(text)
                        ? "Receiving new offers"
                        : "Offline".equals(text)
                                ? "New offers paused. Finish any accepted trip."
                                : "Waiting for confirmation");
    }

    private void resetWorkspace() {
        selectedTab = 0;
        onShift = false;
        availabilityKnown = false;
        gpsReady = false;
        switchingOnline = false;
        lastPayoutLoad = 0;
        payouts.reset();
    }

    private void markTripUpdatePending(boolean pending) {
        getPreferences(MODE_PRIVATE).edit().putBoolean(TRIP_UPDATE_PENDING, pending).apply();
    }

    private Button action(LinearLayout content, String label, Runnable callback) {
        var button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(view -> callback.run());
        WorkspaceStyle.button(
                button,
                WorkspaceStyle.RIDER,
                label.equals("Sign in")
                        || label.equals("Start shift")
                        || label.equals("Accept offer")
                        || label.equals("Find available deliveries")
                        || label.equals("Navigate to customer")
                        || label.equals("Enter branch pickup code")
                        || label.equals("Confirm delivered"));
        WorkspaceStyle.add(content, button, 8);
        return button;
    }

    private void refresh(String command) {
        if (busy || !foreground) return;
        String token = vault.read();
        if (!token.matches("[A-Za-z0-9_-]{43}")) {
            status.setText("Enter a valid rider credential.");
            return;
        }
        if (command != null && !token.equals(vault.read())) {
            status.setText("Sign in before changing your shift.");
            return;
        }
        final String shiftCommand =
                pendingShiftStop != null && (command == null || "HEARTBEAT".equals(command))
                        ? pendingShiftStop
                        : command;
        busy = true;
        switchingOnline = "ACTIVE".equals(shiftCommand);
        renderAvailability();
        int requestRevision = ++revision;
        int requestedStopRevision = shiftStopRevision;
        worker.execute(
                () -> {
                    JSONObject result = null;
                    boolean expired = false;
                    boolean update = updateAvailable;
                    org.json.JSONArray tripRows = null;
                    org.json.JSONArray resolvedOffers = null;
                    long serverTime = 0;
                    long responseElapsed = 0;
                    boolean shiftAcknowledged = false;
                    try {
                        if (shiftCommand != null) {
                            PrivateApi.request(
                                    "rider/shift",
                                    "POST",
                                    token,
                                    new JSONObject().put("state", shiftCommand),
                                    null);
                            shiftAcknowledged = true;
                        }
                        result = PrivateApi.request("rider/workspace", "GET", token, null, null);
                        try {
                            var tripResponse =
                                    PrivateApi.request("rider/trips", "GET", token, null, null);
                            responseElapsed = SystemClock.elapsedRealtime();
                            serverTime = tripResponse.optLong("serverTimeMillis");
                            tripRows = tripResponse.optJSONArray("trips");
                            resolvedOffers = tripResponse.optJSONArray("resolvedNotificationIds");
                            if (tripRows != null && resolvedOffers != null) {
                                var resolved = new java.util.HashSet<String>();
                                for (int i = 0; i < resolvedOffers.length(); i++) {
                                    resolved.add(
                                            resolvedOffers
                                                    .optString(i)
                                                    .toLowerCase(java.util.Locale.ROOT));
                                }
                                var active = new org.json.JSONArray();
                                for (int i = 0; i < tripRows.length(); i++) {
                                    var trip = tripRows.optJSONObject(i);
                                    if (trip != null
                                            && !("OFFERED".equals(trip.optString("state"))
                                                    && resolved.contains(
                                                            trip.optString("id")
                                                                    .toLowerCase(
                                                                            java.util.Locale
                                                                                    .ROOT)))) {
                                        active.put(trip);
                                    }
                                }
                                tripRows = active;
                            }
                        } catch (PrivateApi.Rejected error) {
                            if (error.status == 401 || error.status == 403) throw error;
                            // Older compatible APIs may omit grouped trips.
                        } catch (Exception ignored) {
                            // Retain workspace access on a temporary trip read failure.
                        }
                        if (System.currentTimeMillis() - lastUpdateCheck > 300_000) {
                            lastUpdateCheck = System.currentTimeMillis();
                            try {
                                update =
                                        in.gokulsweets.mobile.core.AndroidUpdates.updateAvailable(
                                                BuildConfig.VERSION_CODE);
                            } catch (Exception ignored) {
                                /* Presence and assignments stay available. */
                            }
                        }
                    } catch (PrivateApi.Rejected error) {
                        expired = error.status == 401 || error.status == 403;
                    } catch (Exception ignored) {
                        /* On reconnection, the server will report the shift state. */
                    }
                    final JSONObject workspace = result;
                    final org.json.JSONArray currentTrips = tripRows;
                    final org.json.JSONArray resolvedIds = resolvedOffers;
                    final boolean invalid = expired;
                    final boolean needsUpdate = update;
                    final boolean acknowledged = shiftAcknowledged;
                    final long sampledServerTime = serverTime;
                    final long sampledElapsed = responseElapsed;
                    runOnUiThread(
                            () -> {
                                busy = false;
                                switchingOnline = false;
                                if (isDestroyed()
                                        || !foreground
                                        || requestRevision != revision
                                        || !token.equals(vault.read())) return;
                                if (acknowledged
                                        && requestedStopRevision == shiftStopRevision
                                        && pendingShiftStop != null
                                        && !"HEARTBEAT".equals(shiftCommand))
                                    rememberShiftStop(null);
                                if (invalid) {
                                    rememberShiftStop(null);
                                    vault.clear();
                                    confirmedShift = "";
                                    ++sessionGeneration;
                                    markTripUpdatePending(false);
                                    tripRecovery.setText("");
                                    dismissTripRecovery.setVisibility(View.GONE);
                                    resetWorkspace();
                                    renderAccess();
                                    clearTrips();
                                    jobs.setText("");
                                    onShift = false;
                                    stopLocation();
                                    password.setText("");
                                    status.setText(
                                            "Device access expired or was revoked. Ask your"
                                                    + " supervisor to approve this device.");
                                } else if (workspace == null) {
                                    availabilityKnown = false;
                                    renderAvailability();
                                    dismissTripRecovery.setVisibility(View.GONE);
                                    while (!offerControls.isEmpty()) {
                                        var offer = offerControls.remove(offerControls.size() - 1);
                                        offer.accept().setEnabled(false);
                                        offer.decline().setEnabled(false);
                                    }
                                    displayedTrips = null;
                                    locationHealth.setText(
                                            "Location health unavailable. Reconnect to check.");
                                    status.setText(
                                            "Could not confirm your shift. Reconnect and refresh"
                                                    + " before taking a job.");
                                } else {
                                    if (!token.equals(vault.read())) vault.save(token);
                                    String shift = workspace.optString("shift");
                                    confirmedShift = shift;
                                    workspaceHeading.setText(
                                            "Gokul Rider · " + workspace.optString("name"));
                                    onShift = "ACTIVE".equals(shift) || "STALE".equals(shift);
                                    availabilityKnown = true;
                                    gpsReady =
                                            "FRESH".equals(workspace.optString("locationStatus"));
                                    renderAvailability();
                                    long now = SystemClock.elapsedRealtime();
                                    if (lastPayoutLoad == 0 || now - lastPayoutLoad > 60_000) {
                                        lastPayoutLoad = now;
                                        payouts.refresh();
                                    }
                                    if (System.currentTimeMillis() - lastPushSync > 60_000) {
                                        lastPushSync = System.currentTimeMillis();
                                        syncAlerts(false);
                                    }
                                    if (onShift && pendingShiftStop == null) startLocation();
                                    else stopLocation();
                                    showLocationHealth(workspace.optString("locationStatus"));
                                    tripServerTimeMillis = sampledServerTime;
                                    tripResponseElapsedMillis = sampledElapsed;
                                    if (currentTrips != null) {
                                        RiderNotifications.clearResolved(this, resolvedIds);
                                        renderTrips(currentTrips, token);
                                    } else {
                                        availabilityKnown = false;
                                        renderAvailability();
                                        displayedTrips = null;
                                        for (OfferControls offer : offerControls)
                                            updateOfferControls(offer);
                                    }
                                    dismissTripRecovery.setVisibility(
                                            currentTrips != null && tripRecovery.length() > 0
                                                    ? View.VISIBLE
                                                    : View.GONE);
                                    updateAvailable = needsUpdate;
                                    status.setText(
                                            currentTrips == null
                                                    ? "Trip list unavailable. Refresh to check."
                                                    : needsUpdate
                                                            ? "A newer Gokul Rider build is"
                                                                  + " available."
                                                            : "");
                                    var assignments = workspace.optJSONArray("jobs");
                                    StringBuilder detail = new StringBuilder();
                                    if (assignments == null || assignments.length() == 0)
                                        detail.append(
                                                "No active deliveries. New offers appear here when"
                                                    + " you’re online.");
                                    else
                                        for (int index = 0; index < assignments.length(); index++) {
                                            var order = assignments.optJSONObject(index);
                                            if (order != null)
                                                detail.append("\n")
                                                        .append(order.optString("orderNumber"))
                                                        .append(" · ")
                                                        .append(order.optString("state"));
                                        }
                                    jobs.setText(detail);
                                }
                                if (pendingShiftStop != null
                                        && requestedStopRevision != shiftStopRevision) {
                                    refresh(null);
                                }
                            });
                });
    }

    private void enableAlerts() {
        if (android.os.Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, 22);
            return;
        }
        syncAlerts(true);
    }

    /** Registers the currently approved phone; never persists provider credentials in the UI. */
    private void syncAlerts(boolean report) {
        String token = vault.read();
        if (token.isEmpty()) {
            if (report) alertHealth.setText("Sign in before enabling delivery alerts.");
            return;
        }
        boolean allowed =
                getSystemService(android.app.NotificationManager.class).areNotificationsEnabled()
                        && (android.os.Build.VERSION.SDK_INT < 33
                                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                                        == PackageManager.PERMISSION_GRANTED);
        if (!allowed) {
            worker.execute(
                    () -> {
                        try {
                            PrivateApi.request("rider/push", "DELETE", token, null, null);
                        } catch (Exception ignored) {
                        }
                    });
            alertHealth.setText(
                    "Delivery alerts disabled. Allow notifications in Android settings.");
            return;
        }
        if (com.google.firebase.FirebaseApp.getApps(this).isEmpty()) {
            alertHealth.setText(
                    "Delivery alerts require a configured Firebase build. Keep the app open.");
            return;
        }
        com.google.firebase.messaging.FirebaseMessaging.getInstance()
                .getToken()
                .addOnCompleteListener(
                        task -> {
                            if (!token.equals(vault.read()) || isDestroyed()) return;
                            if (!task.isSuccessful()) {
                                if (report)
                                    alertHealth.setText(
                                            "Could not register with Firebase. Check your"
                                                + " connection and retry.");
                                return;
                            }
                            worker.execute(
                                    () -> {
                                        try {
                                            PrivateApi.request(
                                                    "rider/push",
                                                    "PUT",
                                                    token,
                                                    new JSONObject()
                                                            .put("platform", "ANDROID")
                                                            .put("token", task.getResult()),
                                                    null);
                                            var health =
                                                    PrivateApi.request(
                                                            "rider/push", "GET", token, null, null);
                                            runOnUiThread(
                                                    () -> {
                                                        if (token.equals(vault.read()))
                                                            alertHealth.setText(
                                                                    health.optBoolean("configured")
                                                                            ? "Delivery alerts"
                                                                                    + " registered."
                                                                                    + " Keep your"
                                                                                    + " shift and"
                                                                                    + " location"
                                                                                    + " current."
                                                                            : "Alerts are"
                                                                                  + " registered on"
                                                                                  + " this phone."
                                                                                  + " Ask your"
                                                                                  + " supervisor to"
                                                                                  + " finish server"
                                                                                  + " setup. Keep"
                                                                                  + " the app"
                                                                                  + " open.");
                                                    });
                                        } catch (Exception ignored) {
                                            runOnUiThread(
                                                    () -> {
                                                        if (token.equals(vault.read()))
                                                            alertHealth.setText(
                                                                    "Delivery alerts could not be"
                                                                        + " registered. Retry or"
                                                                        + " keep the app open.");
                                                    });
                                        }
                                    });
                        });
    }

    private void requestShiftStop(String command) {
        String approved = vault.read();
        if (approved.isEmpty()) {
            status.setText("Sign in before changing your shift.");
            return;
        }
        rememberShiftStop(command);
        stopLocation();
        locationHealth.setText(
                "Location stopped on this phone. The shift change will sync when connected.");
        // The current request can finish first. Its acknowledgement cannot clear this stop.
        refresh(null);
        renderAvailability();
    }

    private void rememberShiftStop(String command) {
        shiftStopRevision++;
        pendingShiftStop = command;
        // Write the rider's intent before sending the command, including while offline.
        getPreferences(MODE_PRIVATE).edit().putString(PENDING_SHIFT_STOP, command).commit();
    }

    private void enableLocation() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[] {
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    },
                    21);
        } else if (onShift) startLocation();
        else status.setText("Start your shift to share location for trip matching.");
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == 21 && foreground && onShift) startLocation();
        if (code == 22 && foreground) syncAlerts(true);
    }

    /**
     * Starts the location service only from the visible app after the server confirms active duty.
     */
    private void startLocation() {
        if (!foreground
                || pendingShiftStop != null
                || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                        != PackageManager.PERMISSION_GRANTED) return;
        try {
            startForegroundService(new Intent(this, ShiftLocationService.class));
        } catch (RuntimeException ignored) {
            status.setText("Location service unavailable. Allow location and reopen the app.");
        }
    }

    private void stopLocation() {
        stopService(new Intent(this, ShiftLocationService.class));
    }

    private void showLocationHealth(String health) {
        if (onShift && pendingShiftStop != null) {
            locationHealth.setText(
                    "Location stopped on this phone. The shift change will sync when connected.");
        } else if (!onShift) {
            locationHealth.setText(
                    "STALE".equals(health)
                            ? "Shift connection is stale. Refresh to confirm."
                            : "Location sharing is off.");
        } else if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED) {
            locationHealth.setText("Allow precise location to receive trips.");
        } else if (!getSystemService(LocationManager.class)
                .isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            locationHealth.setText("Turn on GPS to receive trips.");
        } else if ("FRESH".equals(health)) {
            locationHealth.setText("Location current");
        } else {
            locationHealth.setText("Waiting for a fresh GPS fix. Move outside if needed.");
        }
    }

    private void updateOfferControls(OfferControls offer) {
        if (!availabilityKnown || pendingShiftStop != null || !onShift || !gpsReady) {
            offer.deadline().setText("Go online with GPS to accept offers");
            offer.accept().setEnabled(false);
            offer.decline().setEnabled(false);
            return;
        }
        if (tripServerTimeMillis == 0) {
            offer.deadline().setText("Respond before the offer closes");
            offer.accept().setEnabled(!busy);
            offer.decline().setEnabled(!busy);
            return;
        }
        long serverNow =
                tripServerTimeMillis + SystemClock.elapsedRealtime() - tripResponseElapsedMillis;
        long remainingMillis = Math.max(0, offer.expiresAt() * 1000 - serverNow);
        long seconds = (remainingMillis + 999) / 1000;
        offer.deadline()
                .setText(seconds == 0 ? "Offer expired" : "Respond within " + seconds + " seconds");
        offer.accept().setEnabled(seconds > 0 && !busy);
        offer.decline().setEnabled(seconds > 0 && !busy);
    }

    private Button offerAction(
            LinearLayout parent, String label, boolean primary, Runnable callback) {
        var button = new Button(this);
        button.setText(label);
        WorkspaceStyle.button(button, WorkspaceStyle.RIDER, primary);
        button.setOnClickListener(view -> callback.run());
        var params = new LinearLayout.LayoutParams(0, -2, primary ? 2 : 1);
        params.rightMargin = WorkspaceStyle.dp(this, 4);
        parent.addView(button, params);
        return button;
    }

    private void dialCustomer(String phone) {
        try {
            startActivity(new Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null)));
        } catch (ActivityNotFoundException unavailable) {
            status.setText("Calling is unavailable on this device.");
        }
    }

    private void navigateTo(String destinationQuery) {
        Uri destination = Uri.parse("geo:0,0?q=" + Uri.encode(destinationQuery));
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, destination));
        } catch (ActivityNotFoundException unavailable) {
            status.setText("Install a maps app to open directions.");
        }
    }

    private String displayedTrips;

    private void clearTrips() {
        displayedTrips = null;
        tripCards.removeAllViews();
        offerControls.clear();
    }

    private void renderTrips(org.json.JSONArray trips, String token) {
        if (trips != null && trips.toString().equals(displayedTrips)) return;
        clearTrips();
        if (trips != null) displayedTrips = trips.toString();
        if (trips == null || trips.length() == 0) return;
        for (int i = 0; i < trips.length(); i++) {
            JSONObject trip = trips.optJSONObject(i);
            if (trip == null) continue;
            var card = WorkspaceStyle.surface(this, android.graphics.Color.WHITE, 18);
            WorkspaceStyle.add(tripCards, card, 12);
            var title = WorkspaceStyle.text(this, "", 23, WorkspaceStyle.RIDER, true);
            if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
            var stops = trip.optJSONArray("stops");
            String state = trip.optString("state"), id = trip.optString("id");
            String heading =
                    switch (state) {
                        case "IN_PROGRESS" -> "Current trip";
                        case "ACCEPTED" -> "Upcoming pickup";
                        case "OFFERED" -> trip.isNull("revisionOf") ? "New offer" : "Revised offer";
                        default -> state.replace('_', ' ');
                    };
            title.setText(heading + " · " + (stops == null ? 0 : stops.length()) + " stops");
            card.addView(title);
            if ("OFFERED".equals(state) && !trip.isNull("revisionOf")) {
                var revisionLabel = new TextView(this);
                revisionLabel.setText(
                        "Revised offer — review stops and payout. Declining keeps your accepted"
                                + " trip.");
                card.addView(revisionLabel);
            }
            var summary = new TextView(this);
            summary.setText(
                    String.format(
                            java.util.Locale.ENGLISH,
                            "%.1f km · Estimated pickup %s IST · Est. payout ₹%.0f",
                            trip.optLong("metres") / 1000.0,
                            java.time.Instant.ofEpochSecond(trip.optLong("departure"))
                                    .atZone(java.time.ZoneId.of("Asia/Kolkata"))
                                    .format(
                                            java.time.format.DateTimeFormatter.ofPattern(
                                                    "h:mm a", java.util.Locale.ENGLISH)),
                            trip.optDouble("payout", 0)));
            if ("OFFERED".equals(state)) {
                var pay =
                        WorkspaceStyle.text(
                                this,
                                trip.isNull("payout")
                                        ? "Amount unavailable"
                                        : String.format(
                                                java.util.Locale.ENGLISH,
                                                "₹%.2f",
                                                trip.optDouble("payout")),
                                28,
                                WorkspaceStyle.RIDER,
                                true);
                WorkspaceStyle.add(card, pay, 7);
                long minutes =
                        Math.max(0, (trip.optLong("returnAt") - trip.optLong("departure")) / 60);
                summary.setText(
                        String.format(
                                java.util.Locale.ENGLISH,
                                "Estimated pay · %.1f km%s",
                                trip.optLong("metres") / 1000.0,
                                minutes > 0 ? " · about " + minutes + " min" : ""));
                WorkspaceStyle.add(card, summary, 3);
                WorkspaceStyle.add(
                        card,
                        WorkspaceStyle.text(
                                this, "Pickup · Your branch", 16, WorkspaceStyle.INK, true),
                        8);
            }
            if ("ACCEPTED".equals(state)) {
                action(card, "Enter branch pickup code", () -> enterBranchPickupCode(token, id));
                action(
                        card,
                        "Staff using older app? Show your code",
                        () -> showPickupCode(token, id));
            }
            if ("IN_PROGRESS".equals(state)) {
                var forecast = new TextView(this);
                forecast.setText(
                        trip.optBoolean("liveRoadForecast")
                                ? "Expected branch return "
                                        + java.time.Instant.ofEpochSecond(trip.optLong("returnAt"))
                                                .atZone(java.time.ZoneId.of("Asia/Kolkata"))
                                                .format(
                                                        java.time.format.DateTimeFormatter
                                                                .ofPattern(
                                                                        "h:mm a",
                                                                        java.util.Locale.ENGLISH))
                                        + " IST"
                                : "Live road estimate unavailable. Confirm timing with dispatch.");
                card.addView(forecast);
            }
            TextView expiry = new TextView(this);
            if ("OFFERED".equals(state)) card.addView(expiry);
            boolean nextStop = true;
            if (stops != null)
                for (int j = 0; j < stops.length(); j++) {
                    JSONObject stop = stops.optJSONObject(j);
                    if (stop == null) continue;
                    boolean actionable =
                            "IN_PROGRESS".equals(state)
                                    && "OUT_FOR_DELIVERY".equals(stop.optString("state"));
                    var stopPanel =
                            WorkspaceStyle.surface(
                                    this,
                                    actionable && nextStop ? 0xffe7f3ef : WorkspaceStyle.PAPER,
                                    14);
                    WorkspaceStyle.add(card, stopPanel, 10);
                    var row = WorkspaceStyle.text(this, "", 16, WorkspaceStyle.INK, false);
                    row.setText(
                            (actionable && nextStop ? "Next stop\n" : "")
                                    + stop.optInt("sequence")
                                    + ". "
                                    + stop.optString("orderNumber")
                                    + " · "
                                    + stop.optString("state").replace('_', ' ')
                                    + "\n"
                                    + stop.optString("address"));
                    WorkspaceStyle.add(stopPanel, row, 0);
                    String preferredArrival = stop.optString("preferredArrival", "");
                    if (preferredArrival.matches("[0-9]{2}:[0-9]{2}(:[0-9]{2})?"))
                        WorkspaceStyle.add(
                                stopPanel,
                                WorkspaceStyle.text(
                                        this,
                                        "Preferred arrival: "
                                                + preferredArrival.substring(0, 5)
                                                + " IST (not guaranteed)",
                                        14,
                                        WorkspaceStyle.INK,
                                        false),
                                4);
                    if ("ACCEPTED".equals(state)) {
                        String phone =
                                stop.optString("customerPhone", "").replaceAll("[^+0-9]", "");
                        if (phone.matches("\\+?[0-9]{8,15}"))
                            action(stopPanel, "Call customer", () -> dialCustomer(phone));
                    }
                    if (actionable && nextStop) {
                        nextStop = false;
                        String address = stop.optString("address", "");
                        double latitude = stop.optDouble("latitude", Double.NaN);
                        double longitude = stop.optDouble("longitude", Double.NaN);
                        String destination =
                                Double.isFinite(latitude)
                                                && Double.isFinite(longitude)
                                                && Math.abs(latitude) <= 90
                                                && Math.abs(longitude) <= 180
                                        ? latitude + "," + longitude
                                        : address;
                        if (!destination.trim().isEmpty())
                            action(
                                    stopPanel,
                                    "Navigate to customer",
                                    () -> navigateTo(destination));
                        String phone =
                                stop.optString("customerPhone", "").replaceAll("[^+0-9]", "");
                        if (phone.matches("\\+?[0-9]{8,15}"))
                            action(stopPanel, "Call customer", () -> dialCustomer(phone));
                        action(
                                stopPanel,
                                "Enter delivery code",
                                () -> {
                                    var code = new EditText(this);
                                    code.setHint("Customer's 4-digit delivery code");
                                    code.setInputType(
                                            InputType.TYPE_CLASS_NUMBER
                                                    | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
                                    code.setFilters(
                                            new android.text.InputFilter[] {
                                                new android.text.InputFilter.LengthFilter(4)
                                            });
                                    new android.app.AlertDialog.Builder(this)
                                            .setTitle("Confirm customer handover")
                                            .setView(code)
                                            .setNegativeButton("Cancel", null)
                                            .setPositiveButton(
                                                    "Confirm",
                                                    (d, w) -> {
                                                        String entered = code.getText().toString();
                                                        if (!entered.matches("[0-9]{4}")) {
                                                            status.setText(
                                                                    "Enter the four-digit delivery"
                                                                            + " code.");
                                                            return;
                                                        }
                                                        try {
                                                            tripRequest(
                                                                    token,
                                                                    "rider/trips/"
                                                                            + id
                                                                            + "/stops/"
                                                                            + stop.optLong(
                                                                                    "orderId")
                                                                            + "/complete",
                                                                    new JSONObject()
                                                                            .put("code", entered));
                                                        } catch (Exception ignored) {
                                                        }
                                                    })
                                            .show();
                                });
                    }
                }
            if ("OFFERED".equals(state)) {
                String decision = "rider/trips/" + id + "/decision";
                long expiresAt = trip.optLong("expiresAt");
                var actions = new LinearLayout(this);
                WorkspaceStyle.add(card, actions, 8);
                Button decline =
                        offerAction(
                                actions,
                                "Decline",
                                false,
                                () -> tripAction(token, decision, false));
                Button accept =
                        offerAction(
                                actions,
                                "Accept offer",
                                true,
                                () -> tripAction(token, decision, true));
                var controls = new OfferControls(expiresAt, expiry, accept, decline);
                offerControls.add(controls);
                updateOfferControls(controls);
            }
        }
    }

    private void enterBranchPickupCode(String token, String trip) {
        if (busy || !foreground || !token.equals(vault.read())) return;
        var code = new EditText(this);
        code.setHint("6-digit code from shop staff");
        code.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        code.setSaveEnabled(false);
        code.setFilters(
                new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(6)});
        pickupCodeDialog =
                new android.app.AlertDialog.Builder(this)
                        .setTitle("Confirm branch pickup")
                        .setMessage("Enter the code from staff after checking the packages.")
                        .setView(code)
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton(
                                "Confirm",
                                (dialog, which) -> {
                                    String entered = code.getText().toString();
                                    code.setText("");
                                    if (!entered.matches("[0-9]{6}")) {
                                        status.setText("Enter the six-digit branch pickup code.");
                                        return;
                                    }
                                    try {
                                        tripRequest(
                                                token,
                                                "rider/trips/" + trip + "/confirm-pickup",
                                                new JSONObject().put("code", entered));
                                    } catch (Exception ignored) {
                                    }
                                })
                        .show();
    }

    private void showPickupCode(String token, String trip) {
        if (busy || !foreground || !token.equals(vault.read())) return;
        busy = true;
        status.setText("Getting branch pickup code…");
        worker.execute(
                () -> {
                    String code = "";
                    String expiry = "";
                    boolean locked = false;
                    long deadline = 0;
                    try {
                        var result =
                                PrivateApi.request(
                                        "rider/trips/" + trip + "/pickup-code",
                                        "POST",
                                        token,
                                        null,
                                        null);
                        locked = result.isNull("code");
                        if (!locked) code = result.getString("code");
                        var expiration =
                                java.time.OffsetDateTime.parse(result.getString("expiresAt"));
                        deadline = expiration.toInstant().toEpochMilli();
                        expiry =
                                expiration
                                        .atZoneSameInstant(java.time.ZoneId.of("Asia/Kolkata"))
                                        .format(
                                                java.time.format.DateTimeFormatter.ofPattern(
                                                        "h:mm a", java.util.Locale.ENGLISH));
                    } catch (Exception ignored) {
                        /* A fresh code is never shown when the current assignment cannot be verified. */
                    }
                    String shownCode = code;
                    String shownExpiry = expiry;
                    boolean showLocked = locked;
                    long expiresAt = deadline;
                    runOnUiThread(
                            () -> {
                                busy = false;
                                if (isDestroyed() || !foreground || !token.equals(vault.read()))
                                    return;
                                if ((!showLocked && !shownCode.matches("[0-9]{6}"))
                                        || shownExpiry.isEmpty()) {
                                    status.setText(
                                            "Could not get your pickup code. Check your shift and"
                                                    + " try again.");
                                    return;
                                }
                                status.setText(
                                        showLocked
                                                ? "Pickup code unavailable. Check with shop staff."
                                                : "Show this code to branch staff at pickup.");
                                pickupCodeDialog =
                                        new android.app.AlertDialog.Builder(this)
                                                .setTitle("Branch pickup code")
                                                .setMessage(
                                                        showLocked
                                                                ? "Ask for a new code after "
                                                                        + shownExpiry
                                                                        + " IST."
                                                                : shownCode
                                                                        + "\n\n"
                                                                        + "Show this at the branch."
                                                                        + " Valid until "
                                                                        + shownExpiry
                                                                        + " IST.")
                                                .setPositiveButton("Done", null)
                                                .show();
                                var dialog = pickupCodeDialog;
                                Runnable expire =
                                        new Runnable() {
                                            @Override
                                            public void run() {
                                                if (!dialog.isShowing()
                                                        || !token.equals(vault.read())
                                                        || !foreground) return;
                                                long seconds =
                                                        (expiresAt
                                                                        - System.currentTimeMillis()
                                                                        + 999)
                                                                / 1000;
                                                if (seconds <= 0) {
                                                    dialog.setMessage(
                                                            "Pickup code expired. Close this screen"
                                                                + " and request a new code.");
                                                    return;
                                                }
                                                if (!showLocked)
                                                    dialog.setMessage(
                                                            shownCode
                                                                    + "\n"
                                                                    + "Show this code to branch"
                                                                    + " staff. Expires in "
                                                                    + (seconds / 60)
                                                                    + ":"
                                                                    + String.format(
                                                                            java.util.Locale.ROOT,
                                                                            "%02d",
                                                                            seconds % 60));
                                                timer.postDelayed(this, 1000);
                                            }
                                        };
                                expire.run();
                            });
                });
    }

    private void tripAction(String token, String path, Boolean accept) {
        try {
            tripRequest(
                    token, path, accept == null ? null : new JSONObject().put("accept", accept));
        } catch (Exception ignored) {
        }
    }

    private void tripRequest(String token, String path, JSONObject body) {
        if (busy || !foreground || !token.equals(vault.read())) return;
        busy = true;
        long generation = sessionGeneration;
        markTripUpdatePending(true);
        dismissTripRecovery.setVisibility(View.GONE);
        worker.execute(
                () -> {
                    String message = "";
                    boolean unconfirmed = false;
                    try {
                        PrivateApi.request(path, "POST", token, body, null);
                    } catch (PrivateApi.Rejected e) {
                        if (e.status == 408 || e.status == 429 || e.status >= 500) {
                            unconfirmed = true;
                            message = UNCONFIRMED_TRIP;
                        } else {
                            message =
                                    (path.endsWith("/complete")
                                                    && (e.status == 400 || e.status == 409))
                                            ? "Delivery not confirmed. Check the code and delivery"
                                                    + " window, or contact your supervisor."
                                            : path.endsWith("/confirm-pickup")
                                                            && (e.status == 400 || e.status == 409)
                                                    ? "Pickup not confirmed. Check the code from"
                                                          + " shop staff."
                                                    : path.endsWith("/find-available")
                                                                    && e.status == 409
                                                            ? "No eligible delivery offer right"
                                                                  + " now. Try again shortly."
                                                            : "Decision rejected. Check the"
                                                                  + " refreshed trip before trying"
                                                                  + " again.";
                        }
                    } catch (Exception ignored) {
                        unconfirmed = true;
                        message = UNCONFIRMED_TRIP;
                    }
                    final String feedback = message;
                    final boolean pending = unconfirmed;
                    runOnUiThread(
                            () -> {
                                busy = false;
                                if (isDestroyed()
                                        || generation != sessionGeneration
                                        || !token.equals(vault.read())) return;
                                if (feedback.isEmpty() && path.endsWith("/decision")) {
                                    String id =
                                            path.substring(
                                                    "rider/trips/".length(),
                                                    path.length() - "/decision".length());
                                    RiderNotifications.clearResolved(
                                            this, new org.json.JSONArray().put(id));
                                }
                                markTripUpdatePending(pending);
                                tripRecovery.setText(feedback);
                                if (foreground) refresh(null);
                            });
                });
    }

    private void signOut() {
        String token = vault.read();
        ++revision;
        ++sessionGeneration;
        rememberShiftStop(null);
        markTripUpdatePending(false);
        vault.clear();
        confirmedShift = "";
        resetWorkspace();
        renderAccess();
        lastPushSync = 0;
        alertHealth.setText("Delivery alerts: sign in to enable.");
        tripRecovery.setText("");
        dismissTripRecovery.setVisibility(View.GONE);
        getSystemService(android.app.NotificationManager.class).cancelAll();
        onShift = false;
        password.setText("");
        jobs.setText("");
        clearTrips();
        stopLocation();
        status.setText(
                "Signed out. If you were offline, ask your supervisor to revoke the device.");
        if (!token.isEmpty())
            worker.execute(
                    () -> {
                        try {
                            PrivateApi.request("rider/session", "DELETE", token, null, null);
                        } catch (Exception ignored) {
                            /* The server expires stale presence independently. */
                        }
                    });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (!vault.read().isEmpty()) refresh(null);
    }

    @Override
    protected void onStart() {
        super.onStart();
        foreground = true;
        timer.post(poll);
        timer.post(countdown);
    }

    @Override
    protected void onStop() {
        foreground = false;
        if (pickupCodeDialog != null) {
            pickupCodeDialog.dismiss();
            pickupCodeDialog = null;
        }
        ++revision;
        timer.removeCallbacks(poll);
        timer.removeCallbacks(countdown);
        locationHealth.setText("");
        jobs.setText("");
        clearTrips();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }
}
