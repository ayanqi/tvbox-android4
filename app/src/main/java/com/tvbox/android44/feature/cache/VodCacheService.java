package com.tvbox.android44.feature.cache;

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
import com.tvbox.android44.data.local.VodCache;

/** Foreground transfer survives leaving playback or pressing Home. */
public final class VodCacheService extends Service {
    private static final String CHANNEL = "vod_cache";
    private static final int NOTIFICATION_ID = 402;
    private VodCache cache;
    private NotificationManager notifications;
    private final Runnable listener = () -> {
        if (!cache.isActive()) stopSelf();
        else notifications.notify(NOTIFICATION_ID, notification());
    };

    @Override public void onCreate() {
        super.onCreate();
        cache = TvBoxApp.get().vodCache();
        notifications = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) notifications.createNotificationChannel(
                new NotificationChannel(CHANNEL, getString(R.string.cache_manager), NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!cache.isActive()) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        try {
            startForeground(NOTIFICATION_ID, notification());
            cache.removeListener(listener);
            cache.addListener(listener);
            cache.startTransfer();
        } catch (RuntimeException error) {
            cache.serviceUnavailable();
            stopSelf(startId);
        }
        return START_NOT_STICKY;
    }

    private Notification notification() {
        PendingIntent open = PendingIntent.getActivity(this, NOTIFICATION_ID,
                new Intent(this, VodCacheActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        int percent = -1;
        String title = getString(R.string.cache_manager);
        for (VodCache.Task task : cache.snapshot()) if (task.state == VodCache.State.DOWNLOADING) {
            percent = task.percent;
            title = task.media.movieName + " · " + task.media.episodeTitle;
            break;
        }
        return new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(title)
                .setContentText(getString(R.string.cache_downloading))
                .setContentIntent(open)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setProgress(100, Math.max(0, percent), percent < 0)
                .build();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onDestroy() {
        cache.removeListener(listener);
        stopForeground(true);
        super.onDestroy();
    }
}
