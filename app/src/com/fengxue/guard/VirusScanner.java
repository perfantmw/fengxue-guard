package com.fengxue.guard;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 按黑名单扫一遍已安装应用（只读，不动任何应用）。
 *
 * <p>应用清单走两路合并，和游龙的做法一致：{@code getInstalledApplications} 在拿得到
 * 应用列表权限时最全；{@code queryIntentActivities}（桌面 MAIN/LAUNCHER）在 Android 11+
 * 不需要任何权限就能看到所有有桌面的应用，用来补前一路被系统过滤掉的条目。
 *
 * <p>命中结果只回到界面，由用户自己点卸载或结束进程——这里不删、不杀、不改配置。
 */
public final class VirusScanner {

    private VirusScanner() {
    }

    /** 一条命中：哪个应用、命中什么级别、为什么 */
    public static final class Hit {
        public final String pkg;
        public final String label;
        public final boolean certain;
        public final String why;

        Hit(String pkg, String label, boolean certain, String why) {
            this.pkg = pkg;
            this.label = label;
            this.certain = certain;
            this.why = why;
        }
    }

    /**
     * 同步扫描，调用方必须放在后台线程。
     *
     * @return 命中列表，确定级别的排在前面
     */
    public static List<Hit> scan(Context c) {
        List<Hit> out = new ArrayList<Hit>();
        VirusDb.Data db = VirusDb.load(c);
        if (db.isEmpty()) return out;

        PackageManager pm = c.getPackageManager();
        Set<String> seen = new HashSet<String>();

        List<ApplicationInfo> installed = null;
        try {
            installed = pm.getInstalledApplications(PackageManager.GET_META_DATA);
        } catch (Throwable ignored) {
        }
        if (installed != null) {
            for (ApplicationInfo ai : installed) {
                if (ai == null) continue;
                if (c.getPackageName().equals(ai.packageName)) continue;
                check(c, pm, db, ai.packageName, seen, out);
            }
        }

        try {
            Intent launcher = new Intent(Intent.ACTION_MAIN);
            launcher.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> rs = pm.queryIntentActivities(launcher, 0);
            if (rs != null) {
                for (ResolveInfo ri : rs) {
                    if (ri == null || ri.activityInfo == null) continue;
                    String p = ri.activityInfo.packageName;
                    if (c.getPackageName().equals(p)) continue;
                    check(c, pm, db, p, seen, out);
                }
            }
        } catch (Throwable ignored) {
        }

        // 确定级别往前排，方便用户先看最要紧的
        java.util.Collections.sort(out, new java.util.Comparator<Hit>() {
            @Override
            public int compare(Hit a, Hit b) {
                if (a.certain != b.certain) return a.certain ? -1 : 1;
                return a.pkg.compareTo(b.pkg);
            }
        });
        return out;
    }

    private static void check(Context c, PackageManager pm, VirusDb.Data db, String pkg,
                              Set<String> seen, List<Hit> out) {
        if (pkg == null || pkg.isEmpty()) return;
        if (!seen.add(pkg)) return;
        String label = pkg;
        try {
            CharSequence cs = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
            if (cs != null && cs.length() > 0) label = cs.toString();
        } catch (Throwable ignored) {
        }
        VirusDb.Hit h = db.match(pkg, label);
        if (h == null) return;
        out.add(new Hit(pkg, label, h.certain, h.why));
    }
}