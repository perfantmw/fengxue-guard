package com.fengxue.guard;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

/**
 * 特权命令入口（v2.5.8）。**不对外导出**，只有本应用自己的 PendingIntent / 内部调用能进来。
 *
 * 为什么单独拆出来：以前这些参数（arm_pkg / uninstall_pkg / kill_pkg / auto）挂在 MainActivity 上，
 * 而 MainActivity 为了当启动器入口必须 exported="true"。结果设备上任何一个普通应用都能
 * startActivity 带一个 kill_pkg 过来，让风雪防护用 root 把别的软件卸掉 —— 等于对外开了一个免确认卸载器。
 *
 * 这里进来什么都不画，做完就 finish()。参数非法或包名不安全一律丢弃。
 */
public class GuardCmdActivity extends Activity {

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        try {
            run(getIntent());
        } catch (Throwable t) {
            android.util.Log.w("FengxueCmd", "cmd failed: " + t);
        }
        finish();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        try {
            run(intent);
        } catch (Throwable t) {
            android.util.Log.w("FengxueCmd", "cmd failed: " + t);
        }
        finish();
    }

    private void run(Intent i) {
        if (i == null) return;
        String arm = i.getStringExtra("arm_pkg");
        if (arm != null && Shell.isSafePackage(arm)) GuardAccessibilityService.arm(arm);

        String un = i.getStringExtra("uninstall_pkg");
        if (un != null && Shell.isSafePackage(un)) GuardAccessibilityService.arm(un, true);

        final String kill = i.getStringExtra("kill_pkg");
        if (kill != null && Shell.isSafePackage(kill)) {
            final boolean viaShizuku = "shizuku".equals(i.getStringExtra("via"));
            new Thread(new Runnable() {
                @Override
                public void run() {
                    String msg;
                    if (viaShizuku) {
                        String out = Shell.execShizuku("pm uninstall --user 0 " + kill, 15000);
                        msg = out != null && out.contains("Success")
                                ? "已卸载（Shizuku 通道）" + kill : "Shizuku 通道失败：" + out;
                    } else {
                        boolean ok = Shell.forceStop(GuardCmdActivity.this, kill);
                        boolean removed = Shell.uninstall(GuardCmdActivity.this, kill);
                        msg = removed ? "已卸载 " + kill
                                : (ok ? "已强停 " + kill + "（卸载失败）" : "处置失败：后端不可用");
                    }
                    LogStore.add(GuardCmdActivity.this, "处置", msg, msg.startsWith("已") ? 2 : 1);
                }
            }).start();
        }

        if (i.hasExtra("auto")) {
            GuardAccessibilityService.setAuto(this, i.getBooleanExtra("auto", false));
        }
    }
}