package com.fengxue.guard;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Process;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 取"当前最前台的应用"。
 *
 * Android 5.1 之后没有公开 API 拿前台包名，这里用 UsageStatsManager 的事件流：
 * 取最近 8 秒内最后一次 MOVE_TO_FOREGROUND 的包名。需要用户在
 * "有权查看使用情况的应用" 里给本应用授权（一次性操作）。
 *
 * 拿不到时退化为"最近使用的应用"列表让用户自己选。
 */
public final class FrontApp {

    public static final class Info {
        public String pkg = "";
        public String label = "";
        public Drawable icon;
        public int riskScore = -1;      // -1 表示还没扫
        public String level = "";
    }

    /** 是否已获得"使用情况访问"权限 */
    public static boolean hasUsageAccess(Context c) {
        try {
            AppOpsManager ops = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            if (ops == null) return false;
            int mode;
            if (Build.VERSION.SDK_INT >= 29) {
                mode = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(), c.getPackageName());
            } else {
                mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,
                        Process.myUid(), c.getPackageName());
            }
            if (mode == AppOpsManager.MODE_DEFAULT) {
                return c.checkCallingOrSelfPermission(
                        "android.permission.PACKAGE_USAGE_STATS") == PackageManager.PERMISSION_GRANTED;
            }
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 当前前台应用；拿不到返回 null */
    public static Info current(Context c) {
        try {
            UsageStatsManager usm = (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return null;
            long now = System.currentTimeMillis();
            UsageEvents ev = usm.queryEvents(now - 8000, now);
            if (ev == null) return null;
            UsageEvents.Event e = new UsageEvents.Event();
            String last = null;
            long lastTs = 0;
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e);
                if (e.getEventType() == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                    if (e.getTimeStamp() >= lastTs) {
                        lastTs = e.getTimeStamp();
                        last = e.getPackageName();
                    }
                }
            }
            if (last == null) return null;
            if (last.equals(c.getPackageName())) return null;
            if (isLauncher(c, last)) return null;
            if (last.equals("android") || last.startsWith("com.android.systemui")) return null;
            return describe(c, last);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 最近用过的应用（不含本应用与桌面/系统界面），按最后使用时间倒序 */
    public static List<Info> recent(Context c, int limit) {
        List<Info> out = new ArrayList<Info>();
        try {
            UsageStatsManager usm = (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return out;
            long now = System.currentTimeMillis();

            // 事件流比 queryUsageStats 可靠得多：后者在某些 ROM 上只返回极少数条目
            java.util.LinkedHashSet<String> order = new java.util.LinkedHashSet<String>();
            UsageEvents ev = usm.queryEvents(now - 3L * 24 * 3600 * 1000L, now);
            if (ev != null) {
                UsageEvents.Event e = new UsageEvents.Event();
                java.util.TreeMap<Long, String> byTime = new java.util.TreeMap<Long, String>(
                        Collections.<Long>reverseOrder());
                while (ev.hasNextEvent()) {
                    ev.getNextEvent(e);
                    int t = e.getEventType();
                    if (t == UsageEvents.Event.MOVE_TO_FOREGROUND
                            || t == UsageEvents.Event.ACTIVITY_RESUMED) {
                        String p = e.getPackageName();
                        if (p == null) continue;
                        if (p.equals(c.getPackageName())) continue;
                        if (isLauncher(c, p) || p.equals("android")
                                || p.startsWith("com.android.systemui")) continue;
                        byTime.put(e.getTimeStamp(), p);
                    }
                }
                for (String p : byTime.values()) {
                    if (order.size() >= limit * 3) break;
                    order.add(p);
                }
            }

            // 兜底：事件流为空时再用统计接口
            if (order.isEmpty()) {
                List<UsageStats> stats = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY,
                        now - 24 * 3600 * 1000L, now);
                if (stats != null) {
                    List<UsageStats> list = new ArrayList<UsageStats>();
                    for (UsageStats s : stats) {
                        String p = s.getPackageName();
                        if (p == null || p.equals(c.getPackageName())) continue;
                        if (isLauncher(c, p) || p.equals("android")
                                || p.startsWith("com.android.systemui")) continue;
                        if (s.getTotalTimeInForeground() <= 0) continue;
                        list.add(s);
                    }
                    Collections.sort(list, new Comparator<UsageStats>() {
                        @Override
                        public int compare(UsageStats x, UsageStats y) {
                            return Long.compare(y.getLastTimeUsed(), x.getLastTimeUsed());
                        }
                    });
                    for (UsageStats s : list) order.add(s.getPackageName());
                }
            }

            for (String p : order) {
                if (out.size() >= limit) break;
                Info info = describe(c, p);
                if (info != null) out.add(info);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 所有带桌面图标的已安装应用（不依赖使用情况权限），按名称排序 */
    public static List<Info> allLaunchable(Context c) {
        List<Info> out = new ArrayList<Info>();
        try {
            PackageManager pm = c.getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> ris = pm.queryIntentActivities(main, 0);
            if (ris == null) return out;
            java.util.HashSet<String> seen = new java.util.HashSet<String>();
            for (ResolveInfo ri : ris) {
                if (ri == null || ri.activityInfo == null) continue;
                String p = ri.activityInfo.packageName;
                if (p == null || p.equals(c.getPackageName())) continue;
                if (!seen.add(p)) continue;
                if (isLauncher(c, p) || p.equals("android") || p.startsWith("com.android.systemui"))
                    continue;
                Info info = describe(c, p);
                if (info != null) out.add(info);
            }
            Collections.sort(out, new Comparator<Info>() {
                @Override
                public int compare(Info a, Info b) {
                    return a.label.compareToIgnoreCase(b.label);
                }
            });
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static Info describe(Context c, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
            Info i = new Info();
            i.pkg = pkg;
            AndroidPojo pojo = new AndroidPojo(pm, pkg);
            i.label = pojo.label;
            i.icon = pojo.icon;
            return i;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final class AndroidPojo {
        String label = "";
        Drawable icon;

        AndroidPojo(PackageManager pm, String pkg) {
            try {
                label = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
            } catch (Throwable t) {
                label = pkg;
            }
            try {
                icon = pm.getApplicationIcon(pkg);
            } catch (Throwable ignored) {
            }
        }
    }

    private static boolean isLauncher(Context c, String pkg) {
        try {
            Intent i = new Intent(Intent.ACTION_MAIN);
            i.addCategory(Intent.CATEGORY_HOME);
            ResolveInfo ri = c.getPackageManager().resolveActivity(i, PackageManager.MATCH_DEFAULT_ONLY);
            if (ri != null && ri.activityInfo != null) return pkg.equals(ri.activityInfo.packageName);
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 打开"使用情况访问"授权页 */
    public static Intent usageAccessIntent() {
        return new Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS);
    }

    private FrontApp() {
    }
}