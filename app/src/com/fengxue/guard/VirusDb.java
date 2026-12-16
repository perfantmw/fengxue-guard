package com.fengxue.guard;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 黑名单（包名 / 应用名 / 关键字）。
 *
 * <p>接口形态沿用游龙（AGPL-3.0）的 VirusDb：确定性库 + 可疑库各分包名与名称，
 * 另有关键字做包含匹配。但游龙开源副本里的名单是空的（{@code isBlacklisted} 恒 false、
 * 远程拉取是空实现），所以这里把存储和匹配自己实现了一遍，名单来源只有两处：
 *
 * <ol>
 *   <li>{@code assets/virus-seed.txt}：随包发布的种子条目，一行一条，
 *       格式 {@code 级别 包名}，级别取 {@code certain} 或 {@code suspect}，{@code #} 开头是注释；</li>
 *   <li>用户在应用里手动加的条目，存在 shared_prefs 的 {@code virus_db} 里，优先级高于种子。</li>
 * </ol>
 *
 * <p>只做精确包名 / 精确名称匹配，不做模糊猜测：名称类条目一旦按包含匹配，
 * "系统服务""系统更新"这种通用名会把正常应用全命掉。
 */
public final class VirusDb {

    private static final String SP = "virus_db";
    private static final String K_CERTAIN = "certain_pkgs";
    private static final String K_SUSPECT = "suspect_pkgs";
    private static final String K_NAMES = "certain_names";
    private static final String K_KEYS = "keys";
    private static final String SEED = "virus-seed.txt";

    private VirusDb() {
    }

    /** 一条命中结果 */
    public static final class Hit {
        public final boolean certain;
        public final String why;

        Hit(boolean certain, String why) {
            this.certain = certain;
            this.why = why;
        }
    }

    /** 内存里的完整名单：种子 + 用户手动条目 */
    public static final class Data {
        public final Set<String> certainPkgs = new LinkedHashSet<String>();
        public final Set<String> suspectPkgs = new LinkedHashSet<String>();
        public final Set<String> certainNames = new LinkedHashSet<String>();
        public final Set<String> keys = new LinkedHashSet<String>();

        public int total() {
            return certainPkgs.size() + suspectPkgs.size() + certainNames.size() + keys.size();
        }

        public boolean isEmpty() {
            return total() == 0;
        }

        /** 命中就返回原因，没命中返回 null */
        public Hit match(String pkg, String label) {
            String p = pkg == null ? "" : pkg.trim();
            String l = label == null ? "" : label.trim();
            String pl = p.toLowerCase(Locale.ROOT);
            String ll = l.toLowerCase(Locale.ROOT);
            if (!p.isEmpty() && certainPkgs.contains(p)) return new Hit(true, "包名在确定病毒库");
            if (!l.isEmpty()) {
                for (String n : certainNames) {
                    if (n.equalsIgnoreCase(l)) return new Hit(true, "应用名在确定病毒库");
                }
            }
            if (!p.isEmpty() && suspectPkgs.contains(p)) return new Hit(false, "包名在可疑库");
            for (String k : keys) {
                if (k.isEmpty()) continue;
                if (pl.contains(k)) return new Hit(false, "包名含关键字「" + k + "」");
                if (ll.contains(k)) return new Hit(false, "应用名含关键字「" + k + "」");
            }
            return null;
        }
    }

    public static Data load(Context c) {
        Data d = new Data();
        readSeed(c, d);
        SharedPreferences sp = c.getSharedPreferences(SP, Context.MODE_PRIVATE);
        addAll(d.certainPkgs, sp.getString(K_CERTAIN, ""));
        addAll(d.suspectPkgs, sp.getString(K_SUSPECT, ""));
        addAll(d.certainNames, sp.getString(K_NAMES, ""));
        addAll(d.keys, sp.getString(K_KEYS, ""));
        return d;
    }

    private static void readSeed(Context c, Data d) {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(c.getAssets().open(SEED), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int sp = line.indexOf(' ');
                if (sp <= 0) continue;
                String level = line.substring(0, sp).trim().toLowerCase(Locale.ROOT);
                String val = line.substring(sp + 1).trim();
                if (val.isEmpty()) continue;
                if ("certain".equals(level)) d.certainPkgs.add(val);
                else if ("suspect".equals(level)) d.suspectPkgs.add(val);
                else if ("name".equals(level)) d.certainNames.add(val);
                else if ("key".equals(level)) d.keys.add(val.toLowerCase(Locale.ROOT));
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (br != null) br.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void addAll(Set<String> into, String joined) {
        if (joined == null || joined.isEmpty()) return;
        for (String s : joined.split("\n")) {
            s = s.trim();
            if (!s.isEmpty()) into.add(s);
        }
    }

    /** 手动加一条包名。@return false 表示这条已经在库里了 */
    public static boolean addPkg(Context c, String pkg, boolean certain) {
        String p = pkg == null ? "" : pkg.trim();
        if (p.isEmpty()) return false;
        SharedPreferences sp = c.getSharedPreferences(SP, Context.MODE_PRIVATE);
        String key = certain ? K_CERTAIN : K_SUSPECT;
        Set<String> set = new HashSet<String>();
        addAll(set, sp.getString(key, ""));
        if (!set.add(p)) return false;
        sp.edit().putString(key, join(set)).apply();
        return true;
    }

    /** 删一条用户手动加的包名（种子条目删不掉，重启会回来） */
    public static boolean removePkg(Context c, String pkg) {
        SharedPreferences sp = c.getSharedPreferences(SP, Context.MODE_PRIVATE);
        boolean changed = false;
        for (String key : new String[]{K_CERTAIN, K_SUSPECT}) {
            Set<String> set = new HashSet<String>();
            addAll(set, sp.getString(key, ""));
            if (set.remove(pkg)) {
                sp.edit().putString(key, join(set)).apply();
                changed = true;
            }
        }
        return changed;
    }

    /** 用户手动加的全部包名，用于界面展示和删除 */
    public static List<String> manualPkgs(Context c) {
        SharedPreferences sp = c.getSharedPreferences(SP, Context.MODE_PRIVATE);
        Set<String> all = new LinkedHashSet<String>();
        addAll(all, sp.getString(K_CERTAIN, ""));
        addAll(all, sp.getString(K_SUSPECT, ""));
        return new ArrayList<String>(all);
    }

    private static String join(Set<String> set) {
        StringBuilder sb = new StringBuilder();
        for (String s : set) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        return sb.toString();
    }
}