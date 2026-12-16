package com.fengxue.guard;

import android.accessibilityservice.AccessibilityService;
import android.app.AppOpsManager;
import android.app.admin.DeviceAdminReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Process;
import android.service.notification.NotificationListenerService;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;

/**
 * 权限审计：不评分、不猜，只把「谁掌握了能控制你手机的能力」列出来。
 *
 * 检测的是当前真实生效的状态，不是清单里写了什么：
 * - 无障碍 / 通知监听：系统里真的注册了服务的应用
 * - 设备管理器：真的注册了 DeviceAdminReceiver 的应用
 * - 悬浮窗 / 安装未知应用：查 AppOps 当前是否放行
 * - 短信 / 全部文件访问：查授予状态
 */
public final class PermAudit {

    public static final class Entry {
        public String pkg = "";
        public String label = "";
        public Drawable icon;
        public boolean system;
    }

    public static final class Group {
        public String title = "";
        public String tip = "";
        public int level = 1;               // 1 提示 / 2 注意 / 3 重点
        public final List<Entry> entries = new ArrayList<Entry>();
    }

    public static List<Group> audit(Context c) {
        List<Group> out = new ArrayList<Group>();
        String self = c.getPackageName();

        Group acc = group("无障碍服务", "能读屏幕、能代你点击。恶意样本最常用的落地方式，非必要就别开", 3);
        addServices(c, acc, new Intent(AccessibilityService.SERVICE_INTERFACE), self);
        out.add(acc);

        Group adm = group("设备管理器", "能锁屏、清数据、改密码，装了很难卸载", 3);
        addReceivers(c, adm, new Intent(DeviceAdminReceiver.ACTION_DEVICE_ADMIN_ENABLED), self);
        out.add(adm);

        Group nls = group("通知监听", "能读你所有通知，包括验证码短信弹出时的内容", 3);
        addServices(c, nls, new Intent(NotificationListenerService.SERVICE_INTERFACE), self);
        out.add(nls);

        Group sms = group("短信权限", "能收发、读取短信。正常应用极少需要", 2);
        addByPermission(c, sms, self, "android.permission.SEND_SMS",
                "android.permission.RECEIVE_SMS", "android.permission.READ_SMS");
        out.add(sms);

        Group overlay = group("悬浮窗", "能盖在别的应用上画界面，常用于仿冒登录框", 2);
        addByOp(c, overlay, self, AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW);
        out.add(overlay);

        Group install = group("安装未知应用", "能自己拉起安装包安装程序", 2);
        if (Build.VERSION.SDK_INT >= 26) {
            addByOp(c, install, self, "android:request_install_packages");
        }
        out.add(install);

        Group storage = group("全部文件访问", "能读写整个存储，包括别的应用的目录", 1);
        addByPermission(c, storage, self, "android.permission.MANAGE_EXTERNAL_STORAGE");
        out.add(storage);

        Group pkgList = group("读取应用列表", "能枚举你装了哪些应用，用于画像和行为触发", 1);
        addByPermission(c, pkgList, self, "android.permission.QUERY_ALL_PACKAGES");
        out.add(pkgList);

        Group call = group("通话权限", "能拨号、读通话状态", 1);
        addByPermission(c, call, self, "android.permission.CALL_PHONE",
                "android.permission.READ_PHONE_STATE");
        out.add(call);

        // 空组不显示，避免一屏全是「0 个」
        List<Group> shown = new ArrayList<Group>();
        for (Group g : out) {
            if (!g.entries.isEmpty()) shown.add(g);
        }
        return shown;
    }

    private static Group group(String title, String tip, int level) {
        Group g = new Group();
        g.title = title;
        g.tip = tip;
        g.level = level;
        return g;
    }

    private static void addServices(Context c, Group g, Intent intent, String self) {
        try {
            PackageManager pm = c.getPackageManager();
            List<ResolveInfo> ris = pm.queryIntentServices(intent, 0);
            if (ris == null) return;
            HashSet<String> seen = new HashSet<String>();
            for (ResolveInfo ri : ris) {
                if (ri == null || ri.serviceInfo == null) continue;
                String p = ri.serviceInfo.packageName;
                if (p == null || p.equals(self)) continue;
                if (seen.add(p)) addEntry(c, g, p);
            }
            sort(g);
        } catch (Throwable ignored) {
        }
    }

    private static void addReceivers(Context c, Group g, Intent intent, String self) {
        try {
            PackageManager pm = c.getPackageManager();
            List<ResolveInfo> ris = pm.queryBroadcastReceivers(intent, 0);
            if (ris == null) return;
            HashSet<String> seen = new HashSet<String>();
            for (ResolveInfo ri : ris) {
                if (ri == null || ri.activityInfo == null) continue;
                String p = ri.activityInfo.packageName;
                if (p == null || p.equals(self)) continue;
                if (seen.add(p)) addEntry(c, g, p);
            }
            sort(g);
        } catch (Throwable ignored) {
        }
    }

    private static void addByPermission(Context c, Group g, String self, String... perms) {
        try {
            PackageManager pm = c.getPackageManager();
            List<PackageInfo> all = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS);
            for (PackageInfo pi : all) {
                if (pi == null || pi.packageName == null) continue;
                if (pi.packageName.equals(self)) continue;
                String[] req = pi.requestedPermissions;
                if (req == null) continue;
                boolean hit = false;
                for (String r : req) {
                    for (String p : perms) {
                        if (p.equals(r)) {
                            hit = true;
                            break;
                        }
                    }
                    if (hit) break;
                }
                if (!hit) continue;
                if (!reallyGranted(c, pi.packageName, perms)) continue;
                addEntry(c, g, pi.packageName);
            }
            sort(g);
        } catch (Throwable ignored) {
        }
    }

    private static boolean reallyGranted(Context c, String pkg, String[] perms) {
        try {
            for (String p : perms) {
                if (c.getPackageManager().checkPermission(p, pkg) == PackageManager.PERMISSION_GRANTED) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void addByOp(Context c, Group g, String self, String op) {
        try {
            AppOpsManager ops = (AppOpsManager) c.getSystemService(Context.APP_OPS_SERVICE);
            if (ops == null) return;
            PackageManager pm = c.getPackageManager();
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            for (ApplicationInfo ai : apps) {
                if (ai == null || ai.packageName == null) continue;
                if (ai.packageName.equals(self)) continue;
                try {
                    int mode;
                    if (Build.VERSION.SDK_INT >= 29) {
                        mode = ops.unsafeCheckOpNoThrow(op, ai.uid, ai.packageName);
                    } else {
                        mode = ops.checkOpNoThrow(op, ai.uid, ai.packageName);
                    }
                    if (mode == AppOpsManager.MODE_ALLOWED) addEntry(c, g, ai.packageName);
                } catch (Throwable ignored) {
                }
            }
            sort(g);
        } catch (Throwable ignored) {
        }
    }

    private static void addEntry(Context c, Group g, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
            Entry e = new Entry();
            e.pkg = pkg;
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            e.label = String.valueOf(pm.getApplicationLabel(ai));
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    || (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) {
                e.system = true;
            }
            try {
                e.icon = pm.getApplicationIcon(pkg);
            } catch (Throwable ignored) {
            }
            g.entries.add(e);
        } catch (Throwable ignored) {
        }
    }

    private static void sort(final Group g) {
        Collections.sort(g.entries, new Comparator<Entry>() {
            @Override
            public int compare(Entry a, Entry b) {
                if (a.system != b.system) return a.system ? 1 : -1;   // 第三方在前
                return a.label.compareToIgnoreCase(b.label);
            }
        });
    }

    public static boolean isSelf(Context c, String pkg) {
        return pkg != null && pkg.equals(c.getPackageName()) && Process.myUid() >= 0;
    }

    private PermAudit() {
    }
}