package com.example.paymentpanel;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

/**
 * Keeps the withdrawal pipeline (fetch withdraw-requests -> dial USSD -> report result) alive
 * with foreground priority so Android does not throttle it, and so the USSD call activity can
 * still be launched when the app has no visible UI - starting activities from the background is
 * restricted since Android 10, but an active foreground service is exempted.
 *
 * This does not run when the app process has been force-stopped or fully killed by the OS; no
 * app code can restart itself from that state. It only extends how reliably the app keeps working
 * while backgrounded (screen off/locked, no foreground Activity) after Android has already
 * revived the process for the FCM push.
 */
public class WithdrawalForegroundService extends Service {

    private static final String CHANNEL_ID = "withdrawal_processing";
    private static final int NOTIFICATION_ID = 4201;
    // Safety cap so a wake lock can never be held forever if a release call is ever missed.
    private static final long WAKE_LOCK_TIMEOUT_MS = 120_000L;

    private static PowerManager.WakeLock wakeLock;

    public static void start(Context context) {
        Context app = context.getApplicationContext();
        ContextCompat.startForegroundService(app, new Intent(app, WithdrawalForegroundService.class));
    }

    public static void stop(Context context) {
        Context app = context.getApplicationContext();
        app.stopService(new Intent(app, WithdrawalForegroundService.class));
        releaseWakeLock();
    }

    /** Held while a withdrawal is actively being dialed/automated so the CPU can't sleep mid-sequence. */
    public static synchronized void acquireWakeLock(Context context) {
        if (wakeLock != null && wakeLock.isHeld()) return;
        PowerManager pm = (PowerManager) context.getApplicationContext().getSystemService(Context.POWER_SERVICE);
        if (pm == null) return;
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "paymentpanel:withdrawal");
        wakeLock.acquire(WAKE_LOCK_TIMEOUT_MS);
    }

    public static synchronized void releaseWakeLock() {
        if (wakeLock != null && wakeLock.isHeld()) {
            wakeLock.release();
        }
        wakeLock = null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, buildNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIFICATION_ID, buildNotification());
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        // WithdrawalManager/UssdManager run their fetch/dial/report pipeline independently of
        // this service's lifecycle; this service exists only to hold foreground priority and
        // the background-activity-launch exemption while that pipeline is active.
        return START_NOT_STICKY;
    }

    @Nullable
    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        releaseWakeLock();
        super.onDestroy();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager manager = getSystemService(NotificationManager.class);
            if (manager == null) return;
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Payment processing", NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            manager.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification() {
        return new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle("Agent dashboard")
                .setContentText("Completing a payment request...")
                .setSmallIcon(R.mipmap.payment_panel_icon)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .build();
    }
}
