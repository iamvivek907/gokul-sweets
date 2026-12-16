package in.gokulsweets.rider;

import android.Manifest;
import android.app.*;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.location.*;
import android.os.*;
import in.gokulsweets.mobile.core.DeviceCredential;
import in.gokulsweets.mobile.core.PrivateApi;
import org.json.JSONObject;
import java.util.concurrent.Executors;

/** Location-only foreground service for an explicitly started, authenticated shift.
 * No location or credential is written to an intent, notification or disk.
 */
public final class ShiftLocationService extends Service {
    private final java.util.concurrent.ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private volatile boolean running;
    private volatile Location latest;
    private boolean sending;
    private DeviceCredential vault;
    private String token;
    // API 26–29 require explicit provider and status callbacks. A lambda only
    // implements onLocationChanged and can crash when GPS is toggled on duty.
    private final LocationListener listener = new LocationListener() {
        @Override public void onLocationChanged(Location fix) { latest = fix; }

        @Override public void onProviderDisabled(String provider) { latest = null; }

        @Override public void onProviderEnabled(String provider) {
            // Wait for a fresh fix before resuming uploads.
        }

        @Override public void onStatusChanged(String provider, int status, Bundle extras) {
            // The sample timestamp and accuracy determine whether a fix is usable.
        }
    };
    private final Runnable poll=new Runnable(){
        public void run(){
            if(!running)return;
            if(!token.equals(vault.read())||checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED){stopSelf();return;}
            Location fix=latest;
            if(!sending&&fix!=null&&fix.hasAccuracy()&&fix.getAccuracy()<=100&&System.currentTimeMillis()-fix.getTime()<90000){
                sending=true;
                worker.execute(()->{
                    boolean rejected=false;
                    try{
                        if(running&&token.equals(vault.read())) PrivateApi.request("rider/location","POST",token,new JSONObject()
                            .put("latitude",fix.getLatitude()).put("longitude",fix.getLongitude()).put("sampledAtMillis",fix.getTime()).put("accuracy",fix.getAccuracy()),null);
                    }catch(PrivateApi.Rejected e){rejected=e.status==401||e.status==403||e.status==409;}
                    catch(Exception ignored){/* Server expires stale presence; next fresh fix retries. */}
                    final boolean stop=rejected;
                    handler.post(()->{sending=false;if(stop)stopSelf();});
                });
            }
            handler.postDelayed(this,10000);
        }
    };
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(running)return START_NOT_STICKY;
        vault=new DeviceCredential(this);token=vault.read();
        if(token.isEmpty()||checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)!=PackageManager.PERMISSION_GRANTED){stopSelf();return START_NOT_STICKY;}
        try{
            var notifications=getSystemService(NotificationManager.class);
            notifications.createNotificationChannel(new NotificationChannel("rider-shift-location","On-duty location",NotificationManager.IMPORTANCE_LOW));
            var open=PendingIntent.getActivity(this,31,new Intent(this,MainActivity.class),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
            var notification=new Notification.Builder(this,"rider-shift-location").setSmallIcon(android.R.drawable.ic_menu_mylocation)
                .setContentTitle("Gokul Rider · active shift").setContentText("Location shared while on duty. Open app to pause or end shift.")
                .setContentIntent(open).setOngoing(true).build();
            if(Build.VERSION.SDK_INT>=29)startForeground(731,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            else startForeground(731,notification);
            getSystemService(LocationManager.class).requestLocationUpdates(LocationManager.GPS_PROVIDER,5000,0,listener,Looper.getMainLooper());
            running=true;handler.post(poll);
        }catch(SecurityException|IllegalArgumentException e){stopSelf();}
        return START_NOT_STICKY;
    }
    @Override public void onDestroy(){
        running=false;handler.removeCallbacksAndMessages(null);latest=null;
        try{getSystemService(LocationManager.class).removeUpdates(listener);}catch(Exception ignored){}
        worker.shutdownNow();stopForeground(STOP_FOREGROUND_REMOVE);super.onDestroy();
    }
}
