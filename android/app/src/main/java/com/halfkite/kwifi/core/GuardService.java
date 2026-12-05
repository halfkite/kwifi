package com.halfkite.kwifi.core;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import com.halfkite.kwifi.KwifiApp;
import com.halfkite.kwifi.MainActivity;
import com.halfkite.kwifi.R;
import com.halfkite.kwifi.core.Models.StatusSnapshot;

public final class GuardService extends Service implements HotspotEngine.Listener {
    private static final String CHANNEL_ID = "kwifi_guard";
    private static final int NOTIF_ID = 1001;

    private HotspotEngine engine;
    private NotificationManager nm;

    public static void sync(Context ctx, boolean enable) {
        Intent intent = new Intent(ctx, GuardService.class);
        if (enable) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ctx.startForegroundService(intent);
            } else {
                ctx.startService(intent);
            }
        } else {
            ctx.stopService(intent);
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        ensureChannel();
        engine = ((KwifiApp) getApplication()).getEngine();
        engine.setGuardRunning(true);
        engine.resumePolling();

        Notification n = buildNotification(engine.getLatestSnapshot());
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, n);
        }
        engine.addListener(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        return START_STICKY;
    }

    @Override
    public void onSnapshot(StatusSnapshot s) {
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotification(s));
        }
    }

    @Override
    public void onDestroy() {
        if (engine != null) {
            engine.removeListener(this);
            engine.setGuardRunning(false);
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "kwifi 后台守护", NotificationManager.IMPORTANCE_MIN);
            ch.setShowBadge(false);
            ch.setSound(null, null);
            ch.enableVibration(false);
            nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(StatusSnapshot s) {
        Intent launch = new Intent(this, MainActivity.class);
        launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(
                this, 0, launch, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        int online = 0;
        if (s != null && s.clients != null) {
            for (Models.DeviceInfo c : s.clients) {
                if (c.online) online++;
            }
        }
        String title = (s != null && s.active) ? ("热点运行中 · " + s.ssid) : "热点未开启";
        String body = (s != null)
                ? ("在线 " + online + " 台 · ↓ " + HotspotEngine.formatRate(s.inBps) + " · ↑ " + HotspotEngine.formatRate(s.outBps))
                : "正在监控网络状态";

        Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        return b.setSmallIcon(R.drawable.ic_stat_kwifi)
                .setContentTitle(title)
                .setContentText(body)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }
}
