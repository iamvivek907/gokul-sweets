package in.gokulsweets.rider;

import android.app.*;
import android.content.*;
import android.media.AudioAttributes;
import android.media.RingtoneManager;

import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

import in.gokulsweets.mobile.core.DeviceCredential;
import in.gokulsweets.mobile.core.PrivateApi;

import org.json.JSONObject;

import java.util.UUID;

/** Generic expiring rider-offer alerts with stable deduplication and an explicit sound channel. */
public final class RiderNotifications extends FirebaseMessagingService {
    static final String CHANNEL = "rider_offers";

    static void channels(Context context) {
        var channel =
                new NotificationChannel(
                        CHANNEL, "Delivery offers", NotificationManager.IMPORTANCE_HIGH);
        channel.setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build());
        channel.enableVibration(true);
        context.getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    @Override
    public void onMessageReceived(RemoteMessage message) {
        var data = message.getData();
        if (!"rider".equals(data.get("route")) || !CHANNEL.equals(data.get("category"))) return;
        try {
            String id = UUID.fromString(data.get("id")).toString();
            long expiry = Long.parseLong(data.get("expiresAt")) * 1000L;
            if (expiry <= 0 || new DeviceCredential(this).read().isEmpty()) return;
            // FCM enforces delivery TTL. Use its duration to dismiss the generic alert.
            long sentAt = message.getSentTime();
            long displayMillis = Math.max(1, message.getTtl()) * 1000L;
            var manager = getSystemService(NotificationManager.class);
            if (!manager.areNotificationsEnabled()
                    || (android.os.Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                                    != android.content.pm.PackageManager.PERMISSION_GRANTED))
                return;
            var seen = getSharedPreferences("gokul-rider-offers", MODE_PRIVATE);
            if (seen.contains(id)) return;
            var edit = seen.edit();
            for (var entry : seen.getAll().entrySet())
                if (entry.getValue() instanceof Long value && value < sentAt)
                    edit.remove(entry.getKey());
            edit.putLong(id, expiry).apply();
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
            manager.notify(
                    id,
                    1,
                    new Notification.Builder(this, CHANNEL)
                            .setSmallIcon(android.R.drawable.ic_dialog_info)
                            .setContentTitle("New Gokul delivery offer")
                            .setContentText("Open Gokul Rider to review and respond.")
                            .setContentIntent(open)
                            .setVisibility(Notification.VISIBILITY_PRIVATE)
                            .setOnlyAlertOnce(true)
                            .setAutoCancel(true)
                            .setTimeoutAfter(displayMillis)
                            .build());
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
