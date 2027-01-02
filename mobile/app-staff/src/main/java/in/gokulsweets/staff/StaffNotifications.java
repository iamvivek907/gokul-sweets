package in.gokulsweets.staff;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.RingtoneManager;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import java.util.UUID;

/** Renders generic, deduplicated staff alerts through separate Android sound channels. */
public final class StaffNotifications extends FirebaseMessagingService {
    static final String ORDERS = "orders";
    static final String ESCALATIONS = "escalations";

    static void channels(Context context) {
        var manager = context.getSystemService(NotificationManager.class);
        var orders = new NotificationChannel(ORDERS, "New paid orders", NotificationManager.IMPORTANCE_HIGH);
        orders.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build());
        var escalations = new NotificationChannel(ESCALATIONS, "Order escalation", NotificationManager.IMPORTANCE_HIGH);
        escalations.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT).build());
        manager.createNotificationChannel(orders);
        manager.createNotificationChannel(escalations);
    }

    @Override
    public void onMessageReceived(RemoteMessage message) {
        var values = message.getData();
        if (!"queue".equals(values.get("route"))) return;
        try {
            String id = UUID.fromString(values.get("id")).toString();
            String channel = ESCALATIONS.equals(values.get("category")) ? ESCALATIONS : ORDERS;
            if (new in.gokulsweets.mobile.core.DeviceCredential(this).read().isEmpty()) return;
            var seen = getSharedPreferences("gokul-notification-dedupe", MODE_PRIVATE);
            long now = System.currentTimeMillis();
            long remaining = in.gokulsweets.mobile.core.NotificationTiming.remainingMillis(
                    Long.parseLong(values.get("expiresAt")), message.getSentTime(), message.getTtl(), now);
            if (remaining <= 0) return;
            String delivery = id + ":" + (message.getMessageId() == null
                    ? Long.toString(message.getSentTime()) : message.getMessageId());
            if (seen.contains(delivery)) return;
            var cleanup = seen.edit();
            for (var entry : seen.getAll().entrySet()) {
                if (entry.getValue() instanceof Long && now - (Long) entry.getValue() > 300_000) {
                    cleanup.remove(entry.getKey());
                }
            }
            cleanup.putLong(delivery, now).apply();
            channels(this);
            var manager = getSystemService(NotificationManager.class);
            if (!manager.areNotificationsEnabled()) return;
            if (android.os.Build.VERSION.SDK_INT >= 33
                    && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
            var intent = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
            var openQueue = PendingIntent.getActivity(this, 0, intent,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            manager.notify(id, 1, new Notification.Builder(this, channel)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(ESCALATIONS.equals(channel) ? "Gokul order escalation" : "Gokul Staff alert")
                    .setContentText("Open Gokul Staff to check the queue.")
                    .setContentIntent(openQueue).setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setOnlyAlertOnce(false).setAutoCancel(true).setTimeoutAfter(remaining).build());
        } catch (IllegalArgumentException | NullPointerException ignored) {
            // Ignore malformed provider payloads.
        }
    }

    @Override
    public void onNewToken(String provider) {
        var vault = new in.gokulsweets.mobile.core.DeviceCredential(this);
        String credential = vault.read();
        if (credential.isEmpty() || !getSystemService(NotificationManager.class).areNotificationsEnabled()) return;
        try {
            in.gokulsweets.mobile.core.PrivateApi.request("staff/push", "PUT", credential,
                    new org.json.JSONObject().put("platform", "ANDROID").put("token", provider), null);
        } catch (Exception ignored) { /* The next foreground visit retries registration. */ }
    }
}
