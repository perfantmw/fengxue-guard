package com.fengxue.guard;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.List;

/** 实时防护：新装/更新应用自动查杀 + 跟基线对比找"升级夹带" */
public class GuardReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(final Context ctx, Intent intent) {
        if (intent != null && "com.fengxue.guard.TEST_A11Y".equals(intent.getAction())) {
            String t = intent.getStringExtra("target");
            GuardAccessibilityService.showTestOverlay(t == null ? "com.fengxue.dummy4" : t);
            return;
        }
        // 调试/自测用：指定一个包进入观察窗口（期间不自动处置）
        if (intent != null && "com.fengxue.guard.OBSERVE".equals(intent.getAction())) {
            GuardAccessibilityService.observe(ctx, intent.getStringExtra("pkg"), 120000L);
            return;
        }
        if (intent == null || intent.getData() == null) return;
        final String pkg = intent.getData().getSchemeSpecificPart();
        if (pkg == null || pkg.equals(ctx.getPackageName())) return;
        final PendingResult pr = goAsync();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    scanOne(ctx, pkg);
                } catch (Throwable ignored) {
                } finally {
                    try {
                        pr.finish();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }).start();
    }

    private void scanOne(Context ctx, String pkg) {
        PackageManager pm = ctx.getPackageManager();
        PackageInfo pi;
        try {
            pi = pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS | PackageManager.GET_SIGNATURES);
        } catch (Throwable t) {
            return;
        }
        List<Engine.App> dummy = new java.util.ArrayList<Engine.App>();
        Engine.App a = Engine.scanApkFile(ctx, new java.io.File(
                pi.applicationInfo == null ? "" : pi.applicationInfo.sourceDir));
        if (a == null) return;
        dummy.add(a);

        // —— 基线比对：升级后偷偷加权限、加无障碍、换签名，都在这里现形 ——
        List<Baseline.Change> changes = Baseline.checkAfterUpdate(ctx,
                pkg, a.score < 0 ? 0 : a.score);
        if (!changes.isEmpty()) {
            int lvl = Baseline.maxLevel(changes);
            String brief = Baseline.describe(changes, 4);
            LogStore.add(ctx, Baseline.TAG,
                    a.label + " 发生变化（" + changes.size() + " 项）：" + brief, lvl >= 3 ? 2 : 1);
            if (lvl >= 2) {
                notifyChange(ctx, a, brief, changes.size());
            }
        }

        if (a.score < 25) {
            LogStore.add(ctx, "实时", "新装应用通过检查：" + a.label + "（" + a.score + " 分）", 0);
            return;
        }
        LogStore.add(ctx, "实时", "新装应用风险 " + a.score + " 分（" + a.level + "）：" + a.label + " / " + a.pkg, 2);
        notifyRisk(ctx, a);
    }

    private void notifyChange(Context ctx, Engine.App a, String brief, int count) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel("alert",
                        "风险提醒", NotificationManager.IMPORTANCE_HIGH));
            }
            Intent i = new Intent(ctx, MainActivity.class);
            int pf = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
            PendingIntent pi = PendingIntent.getActivity(ctx, ("c" + a.pkg).hashCode(), i, pf);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, "alert") : new Notification.Builder(ctx);
            b.setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setContentTitle(a.label + " 升级后有 " + count + " 处变化")
                    .setContentText(brief)
                    .setStyle(new Notification.BigTextStyle().bigText(a.label + "\n" + brief))
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(3000 + (a.pkg.hashCode() & 0xFF), b.build());
        } catch (Throwable ignored) {
        }
    }

    private void notifyRisk(Context ctx, Engine.App a) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel("alert",
                        "风险提醒", NotificationManager.IMPORTANCE_HIGH));
            }
            Intent i = new Intent(ctx, MainActivity.class);
            i.putExtra("focus", a.pkg);
            int pf = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
            PendingIntent pi = PendingIntent.getActivity(ctx, a.pkg.hashCode(), i, pf);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(ctx, "alert") : new Notification.Builder(ctx);
            String first = a.hits.isEmpty() ? "命中多项风险规则" : a.hits.get(0).text;
            b.setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setContentTitle("新装应用有风险：" + a.level + " " + a.score + " 分")
                    .setContentText(a.label + "：" + first)
                    .setStyle(new Notification.BigTextStyle().bigText(a.label + "\n" + first))
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(2000 + (a.pkg.hashCode() & 0xFF), b.build());
        } catch (Throwable ignored) {
        }
    }
}