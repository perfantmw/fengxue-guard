package com.fengxue.guard;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import android.text.TextUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** 系统体检：把"能被远程控制/盗号"的开关逐项查出来，并给出可点的修复入口 */
public final class Checkup {

    public static final class Item {
        public String title;
        public String desc;
        public int state; // 0 正常 1 注意 2 危险
        public Intent fix;

        Item(String title, String desc, int state, Intent fix) {
            this.title = title;
            this.desc = desc;
            this.state = state;
            this.fix = fix;
        }
    }

    public static List<Item> run(Context c) {
        List<Item> out = new ArrayList<Item>();

        // 1. 无障碍服务
        String acc = "";
        try {
            acc = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        } catch (Throwable ignored) {
        }
        List<String> accList = new ArrayList<String>();
        if (!TextUtils.isEmpty(acc)) {
            for (String s : acc.split(":")) {
                if (!TextUtils.isEmpty(s) && !s.startsWith(c.getPackageName())) accList.add(s);
            }
        }
        out.add(new Item("无障碍服务",
                accList.isEmpty() ? "没有第三方应用开启无障碍，正常"
                        : "有 " + accList.size() + " 个第三方无障碍服务在运行：" + join(accList)
                        + "\n无障碍能读取屏幕、模拟点击，是远控木马的首选入口",
                accList.isEmpty() ? 0 : 2,
                new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));

        // 2. 设备管理器
        List<String> admins = new ArrayList<String>();
        try {
            android.app.admin.DevicePolicyManager dpm =
                    (android.app.admin.DevicePolicyManager) c.getSystemService(Context.DEVICE_POLICY_SERVICE);
            if (dpm != null && dpm.getActiveAdmins() != null) {
                for (android.content.ComponentName cn : dpm.getActiveAdmins()) {
                    if (!cn.getPackageName().equals(c.getPackageName())) admins.add(cn.getPackageName());
                }
            }
        } catch (Throwable ignored) {
        }
        out.add(new Item("设备管理器",
                admins.isEmpty() ? "没有额外应用持有设备管理器权限"
                        : "有 " + admins.size() + " 个应用持有设备管理器：" + join(admins)
                        + "\n该权限可锁屏、清空数据、防止卸载",
                admins.isEmpty() ? 0 : 2,
                new Intent("android.app.action.DEVICE_ADMIN_SETTINGS")));

        // 3. 未知来源安装
        boolean unknown = false;
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                unknown = c.getPackageManager().canRequestPackageInstalls();
            } else {
                unknown = Settings.Secure.getInt(c.getContentResolver(),
                        Settings.Secure.INSTALL_NON_MARKET_APPS, 0) == 1;
            }
        } catch (Throwable ignored) {
        }
        out.add(new Item("未知来源安装",
                unknown ? "本应用已被允许安装未知来源应用（这本身不是问题，但请确认没有流氓 App 利用它静默装马）"
                        : "当前未授权安装未知来源应用",
                unknown ? 1 : 0, null));

        // 4. Root
        String[] suPaths = new String[]{"/system/bin/su", "/system/xbin/su", "/sbin/su",
                "/system/sd/xbin/su", "/system/bin/failsafe/su", "/data/local/su", "/data/local/bin/su"};
        boolean root = false;
        for (String p : suPaths) {
            if (new File(p).exists()) {
                root = true;
                break;
            }
        }
        String tags = Build.TAGS == null ? "" : Build.TAGS;
        boolean testKeys = tags.contains("test-keys");
        out.add(new Item("Root 状态",
                root || testKeys ? "检测到 Root 迹象（su 文件或 test-keys）\nRoot 后任何应用拿到授权都可读写全盘数据"
                        : "未检测到 Root 迹象",
                root || testKeys ? 2 : 0, null));

        // 5. Xposed / Hook
        boolean hooked = false;
        try {
            throw new Exception("probe");
        } catch (Throwable t) {
            for (StackTraceElement e : t.getStackTrace()) {
                String cn = e.getClassName();
                if (cn.contains("de.robv.android.xposed") || cn.contains("com.frida")) {
                    hooked = true;
                    break;
                }
            }
        }
        out.add(new Item("Hook 框架",
                hooked ? "运行时发现 Xposed/Frida 注入痕迹" : "未发现 Xposed / Frida 注入痕迹",
                hooked ? 2 : 0, null));

        // 6. ADB / 开发者选项
        boolean adb = false;
        boolean dev = false;
        try {
            adb = Settings.Global.getInt(c.getContentResolver(), Settings.Global.ADB_ENABLED, 0) == 1;
            dev = Settings.Global.getInt(c.getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1;
        } catch (Throwable ignored) {
        }
        out.add(new Item("ADB 调试",
                adb ? "USB 调试已开启，连接任意电脑即可安装/读取应用数据" : "USB 调试已关闭",
                adb ? 1 : 0,
                new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)));

        // 7. 模拟器
        boolean emu = Build.FINGERPRINT.startsWith("generic")
                || Build.FINGERPRINT.contains("vbox")
                || Build.MODEL.contains("Emulator")
                || Build.MODEL.contains("Android SDK built for")
                || Build.HARDWARE.contains("goldfish")
                || Build.HARDWARE.contains("ranchu");
        out.add(new Item("运行环境",
                emu ? "当前运行在模拟器中，部分加固/风控功能会失效" : "真实设备环境",
                emu ? 1 : 0, null));

        // 8. 自签名/调试版应用（用户应用里的 debug 版）
        List<String> dbg = new ArrayList<String>();
        try {
            PackageManager pm = c.getPackageManager();
            for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
                if ((ai.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0
                        && (ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                        && !ai.packageName.equals(c.getPackageName())) {
                    dbg.add(String.valueOf(pm.getApplicationLabel(ai)));
                }
            }
        } catch (Throwable ignored) {
        }
        out.add(new Item("可调试应用",
                dbg.isEmpty() ? "没有第三方应用以可调试模式安装"
                        : dbg.size() + " 个应用是可调试版本：" + join(dbg) + "\n可调试版本可被任意程序附加调试器读取内存",
                dbg.isEmpty() ? 0 : 1, null));

        return out;
    }

    private static String join(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append("、");
            if (i >= 3) {
                sb.append("…共").append(list.size()).append("项");
                break;
            }
            String s = list.get(i);
            int slash = s.indexOf('/');
            sb.append(slash > 0 ? s.substring(0, slash) : s);
        }
        return sb.toString();
    }

    private Checkup() {
    }
}