package com.tvbox.android44.feature.settings;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import androidx.core.app.NotificationCompat;

import com.tvbox.android44.R;
import com.tvbox.android44.app.TvBoxApp;
import com.tvbox.android44.feature.main.MainActivity;

/** Keep the user-initiated transfer alive when the app leaves the screen. */
public final class UpdateDownloadService extends Service {
    public static final String OPEN_UPDATE = "com.tvbox.android44.OPEN_UPDATE";
    private static final String CHANNEL = "ota_download";
    private static final int NOTIFICATION_ID = 401;
    private NotificationManager notifications;
    private UpdateDownload download;
    private final Runnable progressListener = () -> {
        if (download.isActive()) notifications.notify(NOTIFICATION_ID, buildNotification());
    };

    @Override public void onCreate() {
        super.onCreate();
        download = TvBoxApp.get().updateDownload();
        notifications = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            notifications.createNotificationChannel(new NotificationChannel(CHANNEL,
                    getString(R.string.update_available_title), NotificationManager.IMPORTANCE_LOW));
        }
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!download.isActive()) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        try {
            startForeground(NOTIFICATION_ID, buildNotification());
            download.addListener(progressListener);
            download.startTransfer();
        } catch (IllegalStateException | SecurityException error) {
            download.serviceUnavailable();
        }
        return START_NOT_STICKY;
    }

    private Notification buildNotification() {
        Intent intent = new Intent(this, MainActivity.class).setAction(OPEN_UPDATE)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent open = PendingIntent.getActivity(this, NOTIFICATION_ID, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        int percent = download.percent();
        return new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(percent < 0 ? getString(R.string.downloading_update)
                        : getString(R.string.ota_download_progress, percent))
                .setContentIntent(open)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setProgress(100, Math.max(percent, 0), percent < 0)
                .build();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        download.removeListener(progressListener);
        stopForeground(true);
        super.onDestroy();
    }
}
