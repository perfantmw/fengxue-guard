package com.fengxue.guard;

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

/** 后台摇一摇监听（前台服务，常驻通知可随时关闭） */
public class ShakeService extends Service {

    public static final String ACTION_START = "com.fengxue.guard.SHAKE_START";
    public static final String ACTION_STOP = "com.fengxue.guard.SHAKE_STOP";
    public static volatile boolean running = false;
    private static final int NOTIF_ID = 1002;

    private ShakeDetector detector;
    private static volatile ShakeService inst;

    /** 界面上改了摇晃力度，让还在跑的后台监听立刻换阈值 */
    public static void reloadThreshold(android.content.Context c) {
        ShakeService s = inst;
        if (s != null && s.detector != null) s.detector.reloadThreshold(c);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        inst = this;
        detector = new ShakeDetector(this, new ShakeDetector.Listener() {
            @Override
            public void onShake() {
                trigger();
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForegroundCompat();
        detector.start(this);
        running = true;
        return START_STICKY;
    }

    private void trigger() {
        // 顺序刻意这样：能定位到「正在占屏的那个应用」才走二选一面板；
        // 定位不到（桌面被劫持、全屏覆盖层拿不到前台包）就别让用户对着一片糊住的屏幕二选一，
        // 直接进急救页——那里第一件事是抢回屏幕，不需要用户看清任何东西。
        if (GuardAccessibilityService.isRunning()) {
            if (GuardAccessibilityService.showPanelNow()) return;
            ShakeDetector.buzzPattern(this);
            LogStore.add(this, "紧急", "摇一摇定位不到前台应用，改走急救页", 2);
            try {
                Intent e = new Intent(this, EmergencyActivity.class);
                e.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                startActivity(e);
                return;
            } catch (Throwable ignored) {
            }
        }

        ShakeDetector.buzzPattern(this);
        LogStore.add(this, "紧急", "后台摇一摇触发卸载确认", 2);

        // 1. 尝试直接弹出卸载确认窗（前台时通常成功）
        try {
            Intent i = new Intent(this, UninstallPromptActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(i);
        } catch (Throwable ignored) {
        }
        // 2. 同时发全屏意图通知，锁屏/后台受限时也能弹出来
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            ensureAlertChannel(nm);
            int pf = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
            Intent act = new Intent(this, UninstallPromptActivity.class);
            act.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pi = PendingIntent.getActivity(this, 9001, act, pf);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, "alert") : new Notification.Builder(this);
            b.setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setContentTitle("摇一摇：要卸载当前应用吗？")
                    .setContentText("点击打开卸载确认窗")
                    .setPriority(Notification.PRIORITY_MAX)
                    .setFullScreenIntent(pi, true)
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(9001, b.build());
        } catch (Throwable ignored) {
        }
    }

    private void ensureAlertChannel(NotificationManager nm) {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel("alert",
                    "摇一摇弹窗提醒", NotificationManager.IMPORTANCE_HIGH);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);   // 重复创建无副作用
        }
    }

    private void startForegroundCompat() {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel("shake",
                    "摇一摇监听", NotificationManager.IMPORTANCE_MIN));
        }
        int pf = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        PendingIntent pi = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), pf);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "shake") : new Notification.Builder(this);
        b.setContentTitle("摇一摇：随时可卸载前台应用")
                .setContentText("摇动手机三下，弹出卸载确认窗")
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setOngoing(true)
                .setContentIntent(pi);
        Notification n = b.build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        if (detector != null) detector.stop();
        if (inst == this) inst = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }
}