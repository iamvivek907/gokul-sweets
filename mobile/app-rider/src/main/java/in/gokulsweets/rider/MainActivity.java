package in.gokulsweets.rider;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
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
    private TextView alertHealth;
    private LinearLayout tripCards;
    private volatile Location position;
    private final LocationListener locationListener = fix -> position = fix;
    private boolean listening;

    private boolean busy;
    private boolean foreground;
    private boolean onShift;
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
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        var scroll = new ScrollView(this);
        var content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * getResources().getDisplayMetrics().density);
        content.setPadding(padding, padding, padding, padding);
        scroll.setOnApplyWindowInsetsListener(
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
        action(content, "Enable location for matching", this::enableLocation);
        action(content, "Enable delivery alerts", this::enableAlerts);
        action(content, "Start shift", () -> refresh("ACTIVE"));
        action(content, "Pause shift", () -> refresh("PAUSED"));
        action(content, "End shift", () -> refresh("OFF_DUTY"));
        action(content, "Sign out", this::signOut);
        alertHealth=new TextView(this);alertHealth.setText("Delivery alerts: check registration after signing in.");alertHealth.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);content.addView(alertHealth);
        status = new TextView(this);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setText("Enter the credential approved by your branch supervisor.");
        content.addView(status);
        jobs = new TextView(this);
        content.addView(jobs);
        tripCards = new LinearLayout(this);
        tripCards.setOrientation(LinearLayout.VERTICAL);
        content.addView(tripCards);
        credential.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(
                            CharSequence text, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(
                            CharSequence text, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(Editable text) {
                        ++revision;
                        jobs.setText("");
                        tripCards.removeAllViews();
                        if (!text.toString().trim().equals(vault.read())) {
                            String previous = vault.read();
                            vault.clear();lastPushSync=0;
                            getSystemService(android.app.NotificationManager.class).cancelAll();
                            onShift = false;
                            if (!previous.isEmpty())
                                worker.execute(
                                        () -> {
                                            try {
                                                PrivateApi.request(
                                                        "rider/session",
                                                        "DELETE",
                                                        previous,
                                                        null,
                                                        null);
                                            } catch (Exception ignored) {
                                                /* Stale presence expires automatically. */
                                            }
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
            if (command != null) {
                status.setText("Sign in before changing your shift.");
                return;
            }
            vault.clear();
            onShift = false;
        }
        busy = true;
        int requestRevision = ++revision;
        worker.execute(
                () -> {
                    JSONObject result = null;
                    boolean expired = false;
                    boolean update = updateAvailable;
                    org.json.JSONArray tripRows = null;
                    try {
                        if (command != null)
                            PrivateApi.request(
                                    "rider/shift",
                                    "POST",
                                    token,
                                    new JSONObject().put("state", command),
                                    null);
                        result = PrivateApi.request("rider/workspace", "GET", token, null, null);
                        Location fix = position;
                        if ("ACTIVE".equals(result.optString("shift"))
                                && fix != null
                                && System.currentTimeMillis() - fix.getTime() < 120_000
                                && fix.hasAccuracy()
                                && fix.getAccuracy() <= 100) {
                            try {
                                PrivateApi.request(
                                        "rider/location",
                                        "POST",
                                        token,
                                        new JSONObject()
                                                .put("latitude", fix.getLatitude())
                                                .put("longitude", fix.getLongitude()).put("sampledAtMillis",fix.getTime()).put("accuracy",fix.getAccuracy()),
                                        null);
                            } catch (Exception ignored) {
                                /* A stale fix will not qualify for automatic matching. */
                            }
                        }
                        try {
                            tripRows =
                                    PrivateApi.request("rider/trips", "GET", token, null, null)
                                            .optJSONArray("trips");
                        } catch (Exception ignored) {
                            /* Older compatible API may not offer grouped trips. */
                        }
                        if (System.currentTimeMillis()-lastUpdateCheck>300_000) {
                            lastUpdateCheck=System.currentTimeMillis();
                            try {
                                update =
                                        PrivateApi.request("compatibility", "GET", null, null, null)
                                                        .optInt("recommendedBuild")
                                                > BuildConfig.VERSION_CODE;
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
                    final boolean invalid = expired;
                    final boolean needsUpdate = update;
                    runOnUiThread(
                            () -> {
                                busy = false;
                                if (isDestroyed()
                                        || !foreground
                                        || requestRevision != revision
                                        || !token.equals(credential.getText().toString().trim()))
                                    return;
                                if (invalid) {
                                    vault.clear();
                                    onShift = false;
                                    credential.setText("");
                                    status.setText(
                                            "Device access expired or was revoked. Ask your"
                                                    + " supervisor to approve this device.");
                                } else if (workspace == null) {
                                    tripCards.removeAllViews();
                                    status.setText(
                                            "Could not confirm your shift. Reconnect and refresh"
                                                    + " before taking a job.");
                                } else {
                                    if (!token.equals(vault.read())) vault.save(token);
                                    String shift = workspace.optString("shift");
                                    onShift = "ACTIVE".equals(shift);
                                    if (System.currentTimeMillis()-lastPushSync>60_000) {lastPushSync=System.currentTimeMillis();syncAlerts(false);}
                                    if (onShift) startLocation();
                                    else stopLocation();
                                    renderTrips(currentTrips, token);
                                    updateAvailable=needsUpdate;
                                    status.setText(
                                            workspace.optString("name")
                                                    + " · Branch "
                                                    + workspace.optLong("branchId")
                                                    + "\n"
                                                    + shift.replace('_', ' ')
                                                    + (needsUpdate
                                                            ? "\n"
                                                                    + "A newer Gokul Rider build is"
                                                                    + " available."
                                                            : ""));
                                    var assignments = workspace.optJSONArray("jobs");
                                    StringBuilder detail = new StringBuilder("My deliveries");
                                    if (assignments == null || assignments.length() == 0)
                                        detail.append("\nNo active assignments.");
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
                            });
                });
    }

    private void enableAlerts() {
        if(android.os.Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},22);return;
        }
        syncAlerts(true);
    }

    /** Registers the currently approved phone; never persists provider credentials in the UI. */
    private void syncAlerts(boolean report) {
        String token=vault.read();
        if(token.isEmpty()) {if(report)alertHealth.setText("Sign in before enabling delivery alerts.");return;}
        boolean allowed=getSystemService(android.app.NotificationManager.class).areNotificationsEnabled()&&
            (android.os.Build.VERSION.SDK_INT<33||checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED);
        if(!allowed){
            worker.execute(()->{try{PrivateApi.request("rider/push","DELETE",token,null,null);}catch(Exception ignored){}});
            alertHealth.setText("Delivery alerts disabled. Allow notifications in Android settings.");
            return;
        }
        if(com.google.firebase.FirebaseApp.getApps(this).isEmpty()){alertHealth.setText("Delivery alerts require a configured Firebase build. Keep the app open.");return;}
        com.google.firebase.messaging.FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task->{
            if(!task.isSuccessful()||!token.equals(vault.read())||isDestroyed())return;
            worker.execute(()->{
                try{
                    PrivateApi.request("rider/push","PUT",token,new JSONObject().put("platform","ANDROID").put("token",task.getResult()),null);
                    var health=PrivateApi.request("rider/push","GET",token,null,null);
                    runOnUiThread(()->{if(token.equals(vault.read()))alertHealth.setText(health.optBoolean("configured")?"Delivery alerts registered. Keep your shift and location current.":"Push provider is not configured. Keep the app open.");});
                }catch(Exception ignored){runOnUiThread(()->{if(token.equals(vault.read()))alertHealth.setText("Delivery alerts could not be registered. Retry or keep the app open.");});}
            });
        });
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
        if(code==22&&foreground) syncAlerts(true);
    }

    private void startLocation() {
        if (listening
                || !foreground
                || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                        != PackageManager.PERMISSION_GRANTED) return;
        try {
            LocationManager manager = getSystemService(LocationManager.class);
            manager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    5000,
                    10,
                    locationListener,
                    Looper.getMainLooper());
            listening = true;
        } catch (SecurityException | IllegalArgumentException ignored) {
            position = null;
        }
    }

    private void stopLocation() {
        if (listening) getSystemService(LocationManager.class).removeUpdates(locationListener);
        listening = false;
        position = null;
    }

    private void renderTrips(org.json.JSONArray trips, String token) {
        tripCards.removeAllViews();
        if (trips == null || trips.length() == 0) return;
        for (int i = 0; i < trips.length(); i++) {
            JSONObject trip = trips.optJSONObject(i);
            if (trip == null) continue;
            var card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            int padding = Math.round(16 * getResources().getDisplayMetrics().density);
            card.setPadding(padding, padding, padding, padding);
            var background = new GradientDrawable();
            background.setColor(Color.rgb(255, 249, 241));
            background.setCornerRadius(padding);
            card.setBackground(background);
            tripCards.addView(card);
            var title = new TextView(this);
            title.setTextColor(Color.rgb(122, 22, 37));
            title.setTextSize(20);
            var stops = trip.optJSONArray("stops");
            String state = trip.optString("state"), id = trip.optString("id");
            title.setText(
                    (stops == null ? 0 : stops.length()) + " stops · " + state.replace('_', ' '));
            card.addView(title);
            if("OFFERED".equals(state)&&!trip.isNull("revisionOf")){var revisionLabel=new TextView(this);revisionLabel.setText("Revised offer — review stops and payout. Declining keeps your accepted trip.");card.addView(revisionLabel);}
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
            card.addView(summary);
            if ("OFFERED".equals(state)) {
                var expiry=new TextView(this);
                expiry.setText("Respond within "+Math.max(0,trip.optLong("expiresAt")-System.currentTimeMillis()/1000)+" seconds");
                card.addView(expiry);
            }
            if (stops != null)
                for (int j = 0; j < stops.length(); j++) {
                    JSONObject stop = stops.optJSONObject(j);
                    if (stop == null) continue;
                    var row = new TextView(this);
                    row.setTextSize(16);
                    row.setPadding(0, padding / 2, 0, padding / 2);
                    row.setText(
                            stop.optInt("sequence")
                                    + ". "
                                    + stop.optString("orderNumber")
                                    + " · "
                                    + stop.optString("state").replace('_', ' ')
                                    + "\n"
                                    + stop.optString("address"));
                    card.addView(row);
                    if ("IN_PROGRESS".equals(state)
                            && "OUT_FOR_DELIVERY".equals(stop.optString("state")))
                        action(
                                card,
                                "Confirm delivered",
                                () ->
                                        new android.app.AlertDialog.Builder(this)
                                                .setTitle("Confirm customer received order?")
                                                .setNegativeButton("Cancel", null)
                                                .setPositiveButton(
                                                        "Delivered",
                                                        (d, w) ->
                                                                tripAction(
                                                                        token,
                                                                        "rider/trips/"
                                                                                + id
                                                                                + "/stops/"
                                                                                + stop.optLong(
                                                                                        "orderId")
                                                                                + "/complete",
                                                                        null))
                                                .show());
                }
            if ("OFFERED".equals(state)) {
                action(
                        card,
                        "Accept trip",
                        () -> tripAction(token, "rider/trips/" + id + "/decision", true));
                action(
                        card,
                        "Decline trip",
                        () -> tripAction(token, "rider/trips/" + id + "/decision", false));
            }
        }
    }

    private void tripAction(String token, String path, Boolean accept) {
        if (busy || !foreground || !token.equals(vault.read())) return;
        busy = true;
        worker.execute(
                () -> {
                    String message = "Trip updated. Refreshing.";
                    try {
                        PrivateApi.request(
                                path,
                                "POST",
                                token,
                                accept == null ? null : new JSONObject().put("accept", accept),
                                null);
                    } catch (Exception ignored) {
                        message = "Trip response uncertain. Refresh to check its current state.";
                    }
                    final String feedback = message;
                    runOnUiThread(
                            () -> {
                                busy = false;
                                if (foreground && token.equals(vault.read())) {
                                    status.setText(feedback);
                                    refresh(null);
                                }
                            });
                });
    }

    private void signOut() {
        String token = vault.read();
        ++revision;
        vault.clear();
        lastPushSync=0;
        alertHealth.setText("Delivery alerts: sign in to enable.");
        getSystemService(android.app.NotificationManager.class).cancelAll();
        onShift = false;
        credential.setText("");
        jobs.setText("");
        tripCards.removeAllViews();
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
    protected void onStart() {
        super.onStart();
        foreground = true;
        timer.post(poll);
    }

    @Override
    protected void onStop() {
        foreground = false;
        ++revision;
        timer.removeCallbacks(poll);
        jobs.setText("");
        tripCards.removeAllViews();
        stopLocation();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        worker.shutdown();
        super.onDestroy();
    }
}
