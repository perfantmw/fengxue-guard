package com.fengxue.guard;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

/**
 * 自启动与后台驻留审计。
 *
 * 只做「谁能在你没打开它的时候自己动起来」的取证，不杀进程、不禁用组件
 * （禁组件需要 root 或设备管理器，属于会把自己变成恶意软件的路子）。
 */
public final class BootAudit {

    public static final class Entry {
        public String pkg = "";
        public String label = "";
        public Drawable icon;
        public final List<String> ways = new ArrayList<String>();   // 自启动手段
        public int weight;                                          // 加权，用于排序
    }

    public static List<Entry> audit(Context c) {
        List<Entry> out = new ArrayList<Entry>();
        try {
            String self = c.getPackageName();
            java.util.LinkedHashMap<String, Entry> map = new java.util.LinkedHashMap<String, Entry>();

            // 1. 开机广播
            addReceivers(c, map, new Intent(Intent.ACTION_BOOT_COMPLETED), "开机自启", 3, self);
            addReceivers(c, map, new Intent("android.intent.action.QUICKBOOT_POWERON"), "开机自启(厂商)", 3, self);
            addReceivers(c, map, new Intent(Intent.ACTION_LOCKED_BOOT_COMPLETED), "锁屏前自启", 3, self);
            // 2. 网络/时间变化这类"顺带唤醒"
            addReceivers(c, map, new Intent("android.net.conn.CONNECTIVITY_CHANGE"), "网络变化唤醒", 1, self);
            addReceivers(c, map, new Intent(Intent.ACTION_TIME_TICK), "每分钟唤醒", 2, self);
            addReceivers(c, map, new Intent(Intent.ACTION_PACKAGE_ADDED), "监听安装事件", 2, self);

            // 3. 定时任务 / 前台服务
            PackageManager pm = c.getPackageManager();
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            for (ApplicationInfo ai : apps) {
                if (ai == null || ai.packageName == null || ai.packageName.equals(self)) continue;
                int flags = 0;
                try {
                    flags = pm.getPackageInfo(ai.packageName, PackageManager.GET_SERVICES
                            | PackageManager.GET_RECEIVERS).applicationInfo.flags;
                } catch (Throwable ignored) {
                }
                boolean hasJobs = hasJobService(c, ai.packageName);
                boolean hasFg = hasForegroundService(c, ai.packageName);
                if (!hasJobs && !hasFg) continue;
                Entry e = get(map, c, ai.packageName);
                if (e == null) continue;
                if (hasJobs) {
                    e.ways.add("定时任务 JobService");
                    e.weight += 2;
                }
                if (hasFg) {
                    e.ways.add("前台服务常驻");
                    e.weight += 1;
                }
                if (flags >= 0) {
                    // flags 只是为了让编译器不报未使用，真正判断在下面
                }
            }

            for (Entry e : map.values()) {
                if (!e.ways.isEmpty()) out.add(e);
            }
            Collections.sort(out, new Comparator<Entry>() {
                @Override
                public int compare(Entry a, Entry b) {
                    if (a.weight != b.weight) return b.weight - a.weight;
                    return a.label.compareToIgnoreCase(b.label);
                }
            });
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void addReceivers(Context c, java.util.LinkedHashMap<String, Entry> map,
                                     Intent intent, String way, int w, String self) {
        try {
            List<ResolveInfo> ris = c.getPackageManager().queryBroadcastReceivers(intent, 0);
            if (ris == null) return;
            HashSet<String> seen = new HashSet<String>();
            for (ResolveInfo ri : ris) {
                if (ri == null || ri.activityInfo == null) continue;
                String p = ri.activityInfo.packageName;
                if (p == null || p.equals(self)) continue;
                if (!seen.add(p)) continue;
                Entry e = get(map, c, p);
                if (e == null) continue;
                if (!e.ways.contains(way)) {
                    e.ways.add(way);
                    e.weight += w;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static Entry get(java.util.LinkedHashMap<String, Entry> map, Context c, String pkg) {
        Entry e = map.get(pkg);
        if (e != null) return e;
        try {
            PackageManager pm = c.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            e = new Entry();
            e.pkg = pkg;
            e.label = String.valueOf(pm.getApplicationLabel(ai));
            try {
                e.icon = pm.getApplicationIcon(pkg);
            } catch (Throwable ignored) {
            }
            map.put(pkg, e);
            return e;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean hasJobService(Context c, String pkg) {
        try {
            android.content.pm.PackageInfo pi = c.getPackageManager()
                    .getPackageInfo(pkg, PackageManager.GET_SERVICES);
            if (pi.services == null) return false;
            for (android.content.pm.ServiceInfo si : pi.services) {
                if (si.permission != null && si.permission.contains("BIND_JOB_SERVICE")) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean hasForegroundService(Context c, String pkg) {
        try {
            android.content.pm.PackageInfo pi = c.getPackageManager()
                    .getPackageInfo(pkg, PackageManager.GET_PERMISSIONS
                            | PackageManager.GET_SERVICES);
            if (pi.requestedPermissions == null) return false;
            boolean perm = false;
            for (String p : pi.requestedPermissions) {
                if ("android.permission.FOREGROUND_SERVICE".equals(p)) {
                    perm = true;
                    break;
                }
            }
            if (!perm) return false;
            return pi.services != null && pi.services.length > 0;
        } catch (Throwable ignored) {
        }
        return false;
    }

    private BootAudit() {
    }
}