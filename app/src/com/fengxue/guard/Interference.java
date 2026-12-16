package com.fengxue.guard;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.view.accessibility.AccessibilityManager;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 干扰源检测。
 *
 * 弹窗"闪一下就缩回去"只有三种物理原因：
 *   1. 某个无障碍服务调了 performGlobalAction(GLOBAL_ACTION_BACK) —— 直接按返回键关掉我们的界面
 *   2. 某个应用把自己的 Activity 抢到前台 —— 我们的窗口被压到后面
 *   3. 某个应用调了 DevicePolicyManager.lockNow —— 屏幕锁了
 *
 * 普通应用没法阻止别人干这些（那是系统输入注入），但可以把幕后是谁查出来告诉用户，
 * 并且在窗口被挤掉之后自己再弹回来。
 */
public final class Interference {

    public static final class Source {
        public String pkg = "";
        public String label = "";
        public String kind = "";
    }

    /** 当前启用的第三方无障碍服务（能模拟点击、能按返回键的主力嫌疑人） */
    public static List<Source> accessibility(Context c) {
        List<Source> out = new ArrayList<Source>();
        Map<String, String> seen = new HashMap<String, String>();
        try {
            AccessibilityManager am = (AccessibilityManager) c.getSystemService(Context.ACCESSIBILITY_SERVICE);
            if (am == null) return out;
            List<AccessibilityServiceInfo> list =
                    am.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK);
            PackageManager pm = c.getPackageManager();
            for (AccessibilityServiceInfo info : list) {
                if (info == null || info.getId() == null) continue;
                ServiceInfo si = info.getResolveInfo() == null ? null : info.getResolveInfo().serviceInfo;
                String pkg = si != null ? si.packageName : guessPkg(info.getId());
                if (pkg == null || pkg.length() == 0) continue;
                if (pkg.equals(c.getPackageName())) continue;
                if (seen.containsKey(pkg)) continue;
                if (isSystem(pm, pkg)) continue;
                seen.put(pkg, pkg);
                Source s = new Source();
                s.pkg = pkg;
                try {
                    s.label = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
                } catch (Throwable t) {
                    s.label = pkg;
                }
                s.kind = "无障碍";
                out.add(s);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 持有悬浮窗权限的第三方应用（能盖住弹窗做点击劫持） */
    public static List<Source> overlayApps(Context c, List<String> candidates) {
        List<Source> out = new ArrayList<Source>();
        PackageManager pm = c.getPackageManager();
        if (candidates == null) return out;
        for (String pkg : candidates) {
            if (pkg == null || pkg.equals(c.getPackageName())) continue;
            if (isSystem(pm, pkg)) continue;
            if (!canOverlay(c, pkg)) continue;
            Source s = new Source();
            s.pkg = pkg;
            try {
                s.label = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
            } catch (Throwable t) {
                s.label = pkg;
            }
            s.kind = "悬浮窗";
            out.add(s);
        }
        return out;
    }

    /** 一句话汇总，放在弹窗顶部当警示条 */
    public static String warnText(Context c) {
        List<Source> acc = accessibility(c);
        if (acc.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("⚠ 检测到 ");
        sb.append(acc.size()).append(" 个第三方无障碍服务在运行：");
        int i = 0;
        for (Source s : acc) {
            if (i++ >= 3) {
                sb.append(" 等");
                break;
            }
            if (i > 1) sb.append("、");
            sb.append(s.label);
        }
        sb.append("。它们能模拟返回键关闭本窗口，若界面反复消失请先关掉它们。");
        return sb.toString();
    }

    /** 弹窗被外部挤掉的记录，供报告使用 */
    public static void logLost(Context c, String pkg, String why) {
        StringBuilder sb = new StringBuilder("弹窗被外部关闭：");
        sb.append(pkg == null || pkg.length() == 0 ? "未知应用" : pkg);
        if (why != null && why.length() > 0) sb.append("｜").append(why);
        List<Source> acc = accessibility(c);
        if (!acc.isEmpty()) {
            sb.append("｜嫌疑：");
            int i = 0;
            for (Source s : acc) {
                if (i++ >= 2) break;
                if (i > 1) sb.append("、");
                sb.append(s.label).append("(").append(s.pkg).append(")");
            }
        }
        LogStore.add(c, "干扰", sb.toString(), 2);
    }

    private static boolean canOverlay(Context c, String pkg) {
        try {
            android.app.AppOpsManager ops =
                    (android.app.AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            if (ops == null) return false;
            if (android.os.Build.VERSION.SDK_INT >= 19) {
                int mode = ops.checkOpNoThrow("android:system_alert_window",
                        android.os.Process.myUid(), pkg);
                return mode == android.app.AppOpsManager.MODE_ALLOWED;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String guessPkg(String id) {
        int i = id.indexOf('/');
        return i > 0 ? id.substring(0, i) : id;
    }

    private static boolean isSystem(PackageManager pm, String pkg) {
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return (ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
        } catch (Throwable t) {
            return true;
        }
    }

    private Interference() {
    }
}