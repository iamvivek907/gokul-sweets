package in.gokulsweets.rider;

import android.app.*;
import android.content.*;
import android.media.AudioAttributes;
import android.media.RingtoneManager;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import in.gokulsweets.mobile.core.DeviceCredential;
import in.gokulsweets.mobile.core.PrivateApi;
import in.gokulsweets.mobile.core.NotificationTiming;

import org.json.JSONObject;

import java.util.UUID;

/** Generic expiring rider-offer alerts with stable deduplication and an explicit sound channel. */
public final class RiderNotifications extends FirebaseMessagingService {
    static final String CHANNEL = "rider_offers";
    private static final String ALARM_CHANNEL = "rider_offer_alarm";

    private static String channelFor(NotificationManager manager) {
        var old = manager.getNotificationChannel(CHANNEL);
        // Do not override an existing user's silent or disabled channel choice.
        if (old != null && (old.getImportance() < NotificationManager.IMPORTANCE_HIGH
                || old.getSound() == null)) return CHANNEL;
        return ALARM_CHANNEL;
    }

    static void channels(Context context) {
        var channel =
                new NotificationChannel(
                        ALARM_CHANNEL, "Delivery offer alarm", NotificationManager.IMPORTANCE_HIGH);
        channel.setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT).build());
        channel.enableVibration(true);
        context.getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    private static final String RESOLVED = "gokul-resolved-offers";

    static synchronized void clearResolved(Context context, org.json.JSONArray ids) {
        if (ids == null) return;
        var manager = context.getSystemService(NotificationManager.class);
        var resolved = context.getSharedPreferences(RESOLVED, MODE_PRIVATE);
        var edit = resolved.edit();
        long now = System.currentTimeMillis();
        for (var entry : resolved.getAll().entrySet())
            if (entry.getValue() instanceof Long value && value <= now) edit.remove(entry.getKey());
        for (int i = 0; i < ids.length(); i++) {
            try {
                String id = UUID.fromString(ids.getString(i)).toString();
                edit.putLong(id, NotificationTiming.resolvedUntil(now));
                manager.cancel(id, 1);
            } catch (Exception ignored) { /* malformed identifier */ }
        }
        edit.apply();
    }

    @Override
    public void onMessageReceived(RemoteMessage message) {
        var data = message.getData();
        if (!"rider".equals(data.get("route")) || !CHANNEL.equals(data.get("category"))) return;
        try {
            String id = UUID.fromString(data.get("id")).toString();
            long now = System.currentTimeMillis();
            long displayMillis = NotificationTiming.remainingMillis(
                    Long.parseLong(data.get("expiresAt")), message.getSentTime(), message.getTtl(), now);
            if (displayMillis <= 0 || new DeviceCredential(this).read().isEmpty()
                    || NotificationTiming.isResolved(getSharedPreferences(RESOLVED, MODE_PRIVATE).getLong(id, 0L), now)) return;
            var manager = getSystemService(NotificationManager.class);
            if (!manager.areNotificationsEnabled()
                    || (android.os.Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                                    != android.content.pm.PackageManager.PERMISSION_GRANTED))
                return;
            var seen = getSharedPreferences("gokul-rider-offers", MODE_PRIVATE);
            String delivery = id + ":" + (message.getMessageId() == null
                    ? Long.toString(message.getSentTime()) : message.getMessageId());
            if (seen.contains(delivery)) return;
            var edit = seen.edit();
            for (var entry : seen.getAll().entrySet())
                if (entry.getValue() instanceof Long value && value < now)
                    edit.remove(entry.getKey());
            edit.putLong(delivery, now + displayMillis).apply();
            channels(this);
            var intent =
                    new Intent(this, MainActivity.class)
                            .addFlags(
                                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                                            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            var open =
                    PendingIntent.getActivity(
                            this,
                            0,
                            intent,
                            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            synchronized (RiderNotifications.class) {
                if (NotificationTiming.isResolved(getSharedPreferences(RESOLVED, MODE_PRIVATE).getLong(id, 0L), System.currentTimeMillis())
                        || new DeviceCredential(this).read().isEmpty()) return;
            manager.notify(
                    id,
                    1,
                    new Notification.Builder(this, channelFor(manager))
                            .setSmallIcon(android.R.drawable.ic_dialog_info)
                            .setContentTitle("New Gokul delivery offer")
                            .setContentText("Open Gokul Rider to review and respond.")
                            .setContentIntent(open)
                            .setVisibility(Notification.VISIBILITY_PRIVATE)
                            .setOnlyAlertOnce(false)
                            .setAutoCancel(true)
                            .setTimeoutAfter(displayMillis)
                            .build());
            }
        } catch (IllegalArgumentException | NullPointerException ignored) {
            /* malformed or expired payload */
        }
    }

    @Override
    public void onNewToken(String provider) {
        String credential = new DeviceCredential(this).read();
        if (credential.isEmpty()
                || !getSystemService(NotificationManager.class).areNotificationsEnabled()) return;
        try {
            PrivateApi.request(
                    "rider/push",
                    "PUT",
                    credential,
                    new JSONObject().put("platform", "ANDROID").put("token", provider),
                    null);
        } catch (Exception ignored) {
            /* foreground sync retries */
        }
    }
}
