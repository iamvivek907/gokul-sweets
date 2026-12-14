package in.gokulsweets.rider;

import android.app.Application;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;

/** Initializes FCM even if the notification service starts a cold app process. */
public final class RiderApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        if (FirebaseApp.getApps(this).isEmpty() && !BuildConfig.GOKUL_RIDER_FCM_APP_ID.isEmpty()
                && !BuildConfig.GOKUL_RIDER_FCM_API_KEY.isEmpty() && !BuildConfig.GOKUL_RIDER_FCM_PROJECT_ID.isEmpty()
                && !BuildConfig.GOKUL_RIDER_FCM_SENDER_ID.isEmpty()) {
            FirebaseApp.initializeApp(this, new FirebaseOptions.Builder()
                    .setApplicationId(BuildConfig.GOKUL_RIDER_FCM_APP_ID)
                    .setApiKey(BuildConfig.GOKUL_RIDER_FCM_API_KEY)
                    .setProjectId(BuildConfig.GOKUL_RIDER_FCM_PROJECT_ID)
                    .setGcmSenderId(BuildConfig.GOKUL_RIDER_FCM_SENDER_ID).build());
        }
        RiderNotifications.channels(this);
    }
}
