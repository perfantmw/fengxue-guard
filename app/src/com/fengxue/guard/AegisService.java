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

/**
 * 行为裁决常驻服务：持有 FileObserver，检测到批量删除就调 Judge 过模型。
 * 判定为恶意且后端可用时，直接 am force-stop 掉正在动手的应用，然后给用户发通知。
 */
public class AegisService extends Service implements BehaviorWatch.Listener {

    public static final String CH_KEEP = "aegis";
    public static final String CH_ALERT = "aegis_alert";
    private static final int NOTIF_ID = 5210;
    private static final int ALERT_ID = 5211;

    public static volatile boolean running = false;

    private final android.os.Handler watch = new android.os.Handler(android.os.Looper.getMainLooper());
    private Runnable watchTask;
    private String lastLoopPkg;
    private long lastLoopAt;

    @Override
    public void onCreate() {
        super.onCreate();
        running = true;
        ensureChannels();
        BehaviorWatch.get(this).setListener(this);
        BehaviorWatch.get(this).start();
        startLockWatch();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForegroundCompat();
        if (!BehaviorWatch.get(this).isRunning()) BehaviorWatch.get(this).start();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        running = false;
        stopLockWatch();
        BehaviorWatch.get(this).setListener(null);
        BehaviorWatch.get(this).stop();
        super.onDestroy();
    }

    // ---------------- 抢占前台（lock loop） ----------------

    private void startLockWatch() {
        if (watchTask != null) return;
        watchTask = new Runnable() {
            @Override
            public void run() {
                try {
                    checkLockLoop();
                } catch (Throwable t) {
                    LogStore.add(AegisService.this, "裁决", "抢占检测失败：" + t, 1);
                }
                watch.postDelayed(this, 4000);
            }
        };
        watch.postDelayed(watchTask, 4000);
    }

    private void stopLockWatch() {
        if (watchTask != null) {
            watch.removeCallbacks(watchTask);
            watchTask = null;
        }
    }

    private void checkLockLoop() {
        // 1) 处置弹窗被别人顶掉：最直接的证据，不用等统计
        String covered = LockWatch.takeCoveredBy(this);
        LockWatch.Loop loop = LockWatch.detect(this);
        String pkg = covered != null ? covered : (loop != null ? loop.pkg : null);
        if (pkg == null) return;

        long now = System.currentTimeMillis();
        if (pkg.equals(lastLoopPkg) && now - lastLoopAt < 45000L) return;
        lastLoopPkg = pkg;
        lastLoopAt = now;

        String lb = pkg;
        try {
            FrontApp.Info info = FrontApp.describe(this, pkg);
            if (info != null && info.label != null && info.label.length() > 0) lb = info.label;
        } catch (Throwable t) {
            lb = pkg;
        }
        final String label = lb;
        final String why = loop != null
                ? loop.describe()
                : "风雪防护的处置界面被它顶掉了";

        LogStore.add(this, "拦截", "抢占界面 " + label + "（" + pkg + "）｜" + why, 2);
        // 探测 shell 后端要真跑命令（最长 5 秒）：放后台，探完再回主线程压面板
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Shell.Status st = Shell.status(AegisService.this, true);
                watch.post(new Runnable() {
                    @Override
                    public void run() {
                        showLockPanel(pkg, label, why, st);
                    }
                });
            }
        }, "aegis-probe").start();
    }

    private void showLockPanel(final String pkg, final String label, final String why,
                               final Shell.Status st) {
        if (!OverlayAlert.canDraw(this)) {
            alert("检测到抢占界面：" + label,
                    why + "\n\n没有悬浮窗权限，无法把提示顶到它上面。请到设置里给风雪防护打开「显示在其他应用的上层」。",
                    true);
            return;
        }

        final boolean a11y = GuardAccessibilityService.isEnabled(this);

        if (!st.canKill() && !a11y) {
            // 什么都没有时，别给点了没用的按钮，把路指清楚
            OverlayAlert.showPanel(this,
                    "发现锁机行为，但打不着它：" + label,
                    why + "\n包名：" + pkg
                            + "\n\n没有 root / Shizuku 也可以：打开「无障碍守护」，"
                            + "它能替你按回到桌面，并在卸载确认框里自动点确认。",
                    new String[]{"去开启无障碍守护", "打开应用信息", "知道了"},
                    new Runnable[]{
                            new Runnable() {
                                @Override
                                public void run() {
                                    GuardAccessibilityService.openSettings(AegisService.this);
                                }
                            },
                            new Runnable() {
                                @Override
                                public void run() {
                                    openAppInfo(pkg);
                                }
                            },
                            null
                    }, true, 0);
            return;
        }

        if (!st.canKill() && a11y) {
            OverlayAlert.showPanel(this,
                    "检测到锁机应用：" + label,
                    why + "\n包名：" + pkg
                            + "\n\n点「卸载」后系统会弹确认框，无障碍守护会在它出现的瞬间替你点确认，不等它再抢前台。",
                    new String[]{"卸载它（自动确认）", "先顶回桌面", "知道了"},
                    new Runnable[]{
                            new Runnable() {
                                @Override
                                public void run() {
                                    kill("a:" + pkg);
                                }
                            },
                            new Runnable() {
                                @Override
                                public void run() {
                                    kill("h:" + pkg);
                                }
                            },
                            null
                    }, true, 0);
            return;
        }

        OverlayAlert.showPanel(this,
                "检测到抢占界面：" + label,
                why + "\n包名：" + pkg + "\n后端：" + st.backend,
                new String[]{"击落它（强停 + 卸载）", "只强停", "知道了"},
                new Runnable[]{
                        new Runnable() {
                            @Override
                            public void run() {
                                kill("u:" + pkg);
                            }
                        },
                        new Runnable() {
                            @Override
                            public void run() {
                                kill("s:" + pkg);
                            }
                        },
                        null
                }, true, 0);
    }

    /** 后台线程执行击落，避免卡住主线程（面板按钮回调在主线程） */
    private void kill(final String spec) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String mode = spec.substring(0, 2);
                    String pkg = spec.substring(2);
                    String label = labelFor(pkg);
                    String result;

                    if ("a:".equals(mode)) {
                        // 无障碍路线：先武装，再打开系统卸载确认框，由无障碍服务点击确认
                        GuardAccessibilityService.arm(pkg);
                        result = openUninstallDialog(pkg)
                                ? "已打开卸载确认框，等待自动确认"
                                : "打开卸载确认框失败";
                    } else if ("h:".equals(mode)) {
                        GuardAccessibilityService.arm(pkg);
                        goHome();
                        result = "已顶回桌面";
                    } else if ("u:".equals(mode)) {
                        result = Shell.neutralize(AegisService.this, pkg);
                    } else {
                        result = Shell.forceStop(AegisService.this, pkg) ? "已强停" : "强停失败";
                    }

                    boolean ok = result.startsWith("已");
                    LogStore.add(AegisService.this, "拦截",
                            "处置 " + label + "（" + pkg + "）：" + result, ok ? 2 : 1);

                    if (!"a:".equals(mode)) {
                        try {
                            goHome();
                        } catch (Throwable ignored) {
                        }
                        OverlayAlert.show(AegisService.this,
                                (ok ? "已处置：" : "处置未成功：") + label, result, ok, 6000);
                    }
                } catch (Throwable t) {
                    LogStore.add(AegisService.this, "拦截", "处置异常：" + t, 2);
                }
            }
        }, "aegis-kill").start();
    }

    private String labelFor(String pkg) {
        try {
            FrontApp.Info info = FrontApp.describe(this, pkg);
            if (info != null && info.label != null && info.label.length() > 0) return info.label;
        } catch (Throwable ignored) {
        }
        return pkg;
    }

    private void goHome() {
        try {
            Intent home = new Intent(Intent.ACTION_MAIN);
            home.addCategory(Intent.CATEGORY_HOME);
            home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(home);
        } catch (Throwable ignored) {
        }
    }

    private boolean openUninstallDialog(String pkg) {
        try {
            Intent i = new Intent(Intent.ACTION_DELETE, android.net.Uri.parse("package:" + pkg));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private void openShizuku() {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage("moe.shizuku.privileged.api");
            if (i == null) {
                i = new Intent(Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://shizuku.rikka.app/"));
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    private void openAppInfo(String pkg) {
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:" + pkg));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) {
        }
    }

    // ---------------- 突发事件 ----------------

    @Override
    public void onBurst(final BehaviorWatch.Snapshot s) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    handle(s);
                } catch (Throwable t) {
                    LogStore.add(AegisService.this, "裁决", "分析失败：" + t, 1);
                }
            }
        }, "aegis-judge").start();
    }

    private void handle(BehaviorWatch.Snapshot s) {
        Judge.Verdict v = Judge.decide(this, s, true);

        if (Judge.ALLOW.equals(v.action)) {
            // 放行不打扰用户，但记一条，方便事后翻账
            LogStore.add(this, "裁决", "放行 " + v.appLabel + "｜" + v.reason, 0);
            return;
        }

        if (Judge.KILL.equals(v.action)) {
            Shell.Status st = Shell.status(this, true);
            if (st.canKill() && Shell.isSafePackage(v.appPkg)) {
                boolean ok = Shell.forceStop(this, v.appPkg);
                if (ok) {
                    LogStore.incBlocked(this);
                    LogStore.add(this, "拦截",
                            "已强停 " + v.appLabel + "（" + v.appPkg + "）｜" + v.reason, 2);
                    alert("已拦截：" + v.appLabel,
                            "正在删除文件，已强行停止\n" + v.reason
                                    + "\n后端：" + st.backend, true);
                    return;
                }
                LogStore.add(this, "拦截",
                        "强停失败 " + v.appLabel + "（" + v.appPkg + "）｜" + v.reason, 2);
                alert("拦截失败：" + v.appLabel, "命令发出但进程仍在\n" + v.reason, false);
                return;
            }
            // 有判定但没权限动手：明确说清楚，别装作拦住了
            LogStore.add(this, "裁决",
                    "判恶意但无执行后端：" + v.appLabel + "｜" + v.reason, 2);
            alert("发现恶意删除行为：" + v.appLabel,
                    v.reason + "\n\n没有 root 或 Shizuku，无法强行停止。\n点击进入应用信息手动停止。", false);
            return;
        }

        // ASK：只提醒
        LogStore.add(this, "裁决", "可疑 " + v.appLabel + "｜" + v.reason, 1);
        alert("可疑删除行为：" + v.appLabel, v.reason, false);
    }

    // ---------------- 通知 ----------------

    private void alert(String title, String text, boolean killed) {
        // 后台起 Activity 会被 Android 10+ 直接拒绝，悬浮窗是唯一能立刻出现在眼前的方式
        OverlayAlert.show(this, title, text, killed, killed ? 12000 : 8000);
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        Intent i = new Intent(this, MainActivity.class);
        i.putExtra("tab", 1);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(this, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH_ALERT) : new Notification.Builder(this);
        b.setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .setPriority(Notification.PRIORITY_HIGH);
        if (Build.VERSION.SDK_INT >= 26) b.setChannelId(CH_ALERT);
        nm.notify(ALERT_ID, b.build());
    }

    private void ensureChannels() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        nm.createNotificationChannel(new NotificationChannel(CH_KEEP,
                "行为裁决监视", NotificationManager.IMPORTANCE_MIN));
        NotificationChannel a = new NotificationChannel(CH_ALERT,
                "拦截与告警", NotificationManager.IMPORTANCE_HIGH);
        a.enableVibration(true);
        nm.createNotificationChannel(a);
    }

    private void startForegroundCompat() {
        Intent i = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH_KEEP) : new Notification.Builder(this);
        b.setContentTitle("风雪防护 · 行为裁决运行中")
                .setContentText("监视 " + BehaviorWatch.get(this).watchedDirs().length + " 个目录的文件删除")
                .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
                .setContentIntent(pi)
                .setOngoing(true);
        Notification n = b.build();
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }
}