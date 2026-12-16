package com.fengxue.guard;

import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.SharedPreferences;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * 抢占前台（lock loop）检测。
 *
 * 锁屏勒索类样本的套路不是「画得更靠上层」，而是把自己反复顶到前台，
 * 让防护的处置界面刚露面就被压回去。Activity 与 Activity 之间没有层级可言，
 * 谁最后 startActivity 谁在上，所以只能从「同一个包在极短时间内多次回到前台」这个行为上抓。
 *
 * 这里只看 UsageStats 的前台事件，不读对方任何文件，也不针对具体包名。
 */
public final class LockWatch {

    private static final String PREF = "lock_watch";

    /** 一次抢占判定结果 */
    public static final class Loop {
        public String pkg = "";
        public String label = "";
        public int count;
        public long spanMs;

        public String describe() {
            return label + " 在 " + (spanMs / 1000) + " 秒内 " + count + " 次把自己顶到前台";
        }
    }

    private LockWatch() {
    }

    /** 判定阈值：40 秒内同一应用回到前台 >= 3 次 */
    public static final int COUNT_TRIGGER = 3;
    public static final long WINDOW_MS = 40000L;

    public static Loop detect(Context c) {
        try {
            UsageStatsManager m = (UsageStatsManager) c.getSystemService(Context.USAGE_STATS_SERVICE);
            if (m == null) return null;
            long now = System.currentTimeMillis();
            UsageEvents ev = m.queryEvents(now - WINDOW_MS, now);
            if (ev == null) return null;

            HashMap<String, Integer> n = new HashMap<String, Integer>();
            HashMap<String, long[]> span = new HashMap<String, long[]>();
            UsageEvents.Event e = new UsageEvents.Event();
            while (ev.hasNextEvent()) {
                ev.getNextEvent(e);
                if (e.getEventType() != UsageEvents.Event.MOVE_TO_FOREGROUND) continue;
                String p = e.getPackageName();
                if (p == null || p.equals(c.getPackageName())) continue;
                if (isIgnored(p)) continue;
                Integer v = n.get(p);
                n.put(p, v == null ? 1 : v + 1);
                long[] s = span.get(p);
                if (s == null) span.put(p, new long[]{e.getTimeStamp(), e.getTimeStamp()});
                else s[1] = e.getTimeStamp();
            }

            Loop best = null;
            Iterator<Map.Entry<String, Integer>> it = n.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Integer> en = it.next();
                if (en.getValue() < COUNT_TRIGGER) continue;
                Loop l = new Loop();
                l.pkg = en.getKey();
                l.count = en.getValue();
                long[] s = span.get(l.pkg);
                l.spanMs = s == null ? WINDOW_MS : Math.max(1000L, s[1] - s[0]);
                l.label = labelOf(c, l.pkg);
                if (best == null || l.count > best.count) best = l;
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String labelOf(Context c, String pkg) {
        try {
            FrontApp.Info i = FrontApp.describe(c, pkg);
            if (i != null && i.label != null && i.label.length() > 0) return i.label;
        } catch (Throwable ignored) {
        }
        return pkg;
    }

    /** 桌面、系统界面、自己的界面本就会频繁切换，不算抢占 */
    private static boolean isIgnored(String p) {
        if (p.startsWith("com.android.systemui")) return true;
        if (p.startsWith("com.android.launcher")) return true;
        if (p.startsWith("com.google.android.apps.nexuslauncher")) return true;
        if (p.equals("android")) return true;
        if (p.startsWith("com.fengxue.guard")) return true;
        return false;
    }

    // ---------- 处置界面被挤掉的证据 ----------

    /** 处置弹窗被别的应用顶掉时记一笔，由 AegisService 读取 */
    public static void markCovered(Context c, String byPkg) {
        try {
            SharedPreferences sp = c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            sp.edit().putString("covered_by", byPkg == null ? "" : byPkg)
                    .putLong("covered_at", System.currentTimeMillis()).apply();
        } catch (Throwable ignored) {
        }
    }

    public static String takeCoveredBy(Context c) {
        try {
            SharedPreferences sp = c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            String p = sp.getString("covered_by", "");
            long at = sp.getLong("covered_at", 0L);
            sp.edit().remove("covered_by").remove("covered_at").apply();
            if (p == null || p.length() == 0) return null;
            if (System.currentTimeMillis() - at > 60000L) return null;
            return p;
        } catch (Throwable t) {
            return null;
        }
    }
}