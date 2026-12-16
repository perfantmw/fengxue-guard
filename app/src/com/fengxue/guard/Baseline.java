package com.fengxue.guard;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * 应用基线监控（v1.7 新增子系统）。
 *
 * 思路：给每个应用拍一张"指纹照片"，之后每次升级/重装都重新拍一张对比。
 * 正常升级不会凭空多出短信权限、多出无障碍服务、换掉签名证书 —— 出现这些就是被人动过。
 *
 * 指纹内容：版本号、签名证书摘要、APK 体积、申请的全部权限、组件总数、
 * 是否声明无障碍服务、是否声明设备管理器、上次评分。
 */
public final class Baseline {

    public static final String TAG = "基线";

    public static final class Print {
        public String pkg = "";
        public String label = "";
        public String version = "";
        public int versionCode;
        public String sig = "";
        public long apkSize;
        public int comps;
        public boolean acc;      // 声明了无障碍服务
        public boolean adm;      // 声明了设备管理器
        public int score;
        public final List<String> perms = new ArrayList<String>();
    }

    public static final class Change {
        public int level = 1;      // 1 提示 2 注意 3 危险
        public String text = "";

        Change(int level, String text) {
            this.level = level;
            this.text = text;
        }
    }

    /** 给单个应用拍指纹 */
    public static Print print(Context c, String pkg) {
        try {
            PackageManager pm = c.getPackageManager();
            PackageInfo pi = pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS
                    | PackageManager.GET_SIGNATURES | PackageManager.GET_SERVICES
                    | PackageManager.GET_RECEIVERS);
            Print p = new Print();
            p.pkg = pkg;
            ApplicationInfo ai = pi.applicationInfo;
            p.label = ai == null ? pkg : String.valueOf(pm.getApplicationLabel(ai));
            p.version = pi.versionName == null ? "" : pi.versionName;
            p.versionCode = pi.versionCode;
            p.sig = sigDigest(pi);
            if (ai != null) {
                File f = new File(ai.sourceDir == null ? "" : ai.sourceDir);
                p.apkSize = f.length();
            }
            if (pi.requestedPermissions != null) {
                TreeSet<String> set = new TreeSet<String>();
                for (String s : pi.requestedPermissions) {
                    if (s != null) set.add(s);
                }
                p.perms.addAll(set);
            }
            int comps = 0;
            if (pi.services != null) {
                comps += pi.services.length;
                for (ServiceInfo si : pi.services) {
                    if (si != null && si.permission != null
                            && si.permission.contains("BIND_ACCESSIBILITY_SERVICE")) {
                        p.acc = true;
                    }
                }
            }
            if (pi.receivers != null) {
                comps += pi.receivers.length;
                for (android.content.pm.ActivityInfo r : pi.receivers) {
                    if (r != null && r.permission != null
                            && r.permission.contains("BIND_DEVICE_ADMIN")) {
                        p.adm = true;
                    }
                }
            }
            if (pi.activities != null) comps += pi.activities.length;
            if (pi.providers != null) comps += pi.providers.length;
            p.comps = comps;
            return p;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String sigDigest(PackageInfo pi) {
        try {
            if (pi.signatures == null || pi.signatures.length == 0) return "";
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(pi.signatures[0].toByteArray());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) sb.append(String.format("%02x", d[i]));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** 对比新旧指纹，返回所有变化 */
    public static List<Change> diff(Print old, Print now) {
        List<Change> out = new ArrayList<Change>();
        if (old == null || now == null) return out;

        if (old.sig.length() > 0 && now.sig.length() > 0 && !old.sig.equals(now.sig)) {
            out.add(new Change(3, "签名证书变了（" + old.sig + " → " + now.sig
                    + "），可能是重新打包的仿冒版本"));
        }
        if (now.versionCode < old.versionCode) {
            out.add(new Change(2, "版本回退（" + old.versionCode + " → " + now.versionCode + "）"));
        }
        for (String p : now.perms) {
            if (!old.perms.contains(p)) {
                out.add(new Change(isDangerous(p) ? 3 : 1, "新增权限 " + shortPerm(p)));
            }
        }
        for (String p : old.perms) {
            if (!now.perms.contains(p)) {
                out.add(new Change(1, "移除了权限 " + shortPerm(p)));
            }
        }
        if (!old.acc && now.acc) {
            out.add(new Change(3, "新增无障碍服务：升级后能读屏、能代你点击了"));
        }
        if (!old.adm && now.adm) {
            out.add(new Change(3, "新增设备管理器：升级后能锁屏清数据、更难卸载"));
        }
        if (old.apkSize > 0 && now.apkSize > old.apkSize * 2 && now.apkSize > 8L * 1024 * 1024) {
            out.add(new Change(2, "体积从 " + (old.apkSize / 1024 / 1024) + " MB 涨到 "
                    + (now.apkSize / 1024 / 1024) + " MB，可能塞进了额外载荷"));
        }
        if (old.score > 0 && now.score - old.score >= 15) {
            out.add(new Change(2, "风险分从 " + old.score + " 涨到 " + now.score));
        }
        return out;
    }

    private static boolean isDangerous(String p) {
        return p.contains("SEND_SMS") || p.contains("RECEIVE_SMS") || p.contains("READ_SMS")
                || p.contains("CALL_PHONE") || p.contains("READ_CONTACTS")
                || p.contains("ACCESSIBILITY") || p.contains("MANAGE_EXTERNAL_STORAGE")
                || p.contains("SYSTEM_ALERT_WINDOW") || p.contains("REQUEST_INSTALL_PACKAGES")
                || p.contains("READ_PHONE_STATE") || p.contains("RECORD_AUDIO")
                || p.contains("CAMERA") || p.contains("BIND_DEVICE_ADMIN")
                || p.contains("BIND_NOTIFICATION_LISTENER_SERVICE");
    }

    private static String shortPerm(String p) {
        int i = p.lastIndexOf('.');
        return i > 0 ? p.substring(i + 1) : p;
    }

    // ---------- 存储 ----------

    private static File store(Context c) {
        return new File(c.getFilesDir(), "baseline.txt");
    }

    public static Map<String, Print> load(Context c) {
        Map<String, Print> map = new HashMap<String, Print>();
        File f = store(c);
        if (!f.exists()) return map;
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                Print p = parseLine(line);
                if (p != null) map.put(p.pkg, p);
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (br != null) br.close();
            } catch (Throwable ignored) {
            }
        }
        return map;
    }

    public static void save(Context c, Map<String, Print> map) {
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(store(c));
            StringBuilder sb = new StringBuilder();
            for (Print p : map.values()) sb.append(toLine(p)).append('\n');
            fos.write(sb.toString().getBytes("UTF-8"));
        } catch (Throwable ignored) {
        } finally {
            try {
                if (fos != null) fos.close();
            } catch (Throwable ignored) {
            }
        }
    }

    static String toLine(Print p) {
        StringBuilder sb = new StringBuilder();
        sb.append(esc(p.pkg)).append('\t')
                .append(esc(p.label)).append('\t')
                .append(esc(p.version)).append('\t')
                .append(p.versionCode).append('\t')
                .append(p.sig).append('\t')
                .append(p.apkSize).append('\t')
                .append(p.comps).append('\t')
                .append(p.acc ? 1 : 0).append('\t')
                .append(p.adm ? 1 : 0).append('\t')
                .append(p.score).append('\t');
        for (int i = 0; i < p.perms.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(esc(p.perms.get(i)));
        }
        return sb.toString();
    }

    static Print parseLine(String line) {
        try {
            String[] f = line.split("\t", -1);
            if (f.length < 10) return null;
            Print p = new Print();
            p.pkg = unesc(f[0]);
            p.label = unesc(f[1]);
            p.version = unesc(f[2]);
            p.versionCode = Integer.parseInt(f[3]);
            p.sig = f[4];
            p.apkSize = Long.parseLong(f[5]);
            p.comps = Integer.parseInt(f[6]);
            p.acc = "1".equals(f[7]);
            p.adm = "1".equals(f[8]);
            p.score = Integer.parseInt(f[9]);
            if (f.length > 10 && f[10].length() > 0) {
                for (String s : f[10].split(",")) {
                    if (s.length() > 0) p.perms.add(unesc(s));
                }
            }
            return p;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String esc(String s) {
        return s == null ? "" : s.replace("\t", " ").replace("\n", " ").replace(",", "，");
    }

    private static String unesc(String s) {
        return s == null ? "" : s;
    }

    // ---------- 建立 / 刷新 ----------

    public interface Progress {
        void onProgress(int done, int total, String label);
    }

    public static int establish(Context c, boolean onlyUser, Progress p) {
        Map<String, Print> map = load(c);
        PackageManager pm = c.getPackageManager();
        List<PackageInfo> all = pm.getInstalledPackages(0);
        int total = 0;
        List<String> pkgs = new ArrayList<String>();
        for (PackageInfo pi : all) {
            if (pi == null || pi.packageName == null) continue;
            if (pi.packageName.equals(c.getPackageName())) continue;
            if (onlyUser && pi.applicationInfo != null
                    && (pi.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
            pkgs.add(pi.packageName);
        }
        Collections.sort(pkgs);
        total = pkgs.size();
        int done = 0;
        for (String pkg : pkgs) {
            Print pr = print(c, pkg);
            if (pr != null) map.put(pkg, pr);
            done++;
            if (p != null) p.onProgress(done, total, pr == null ? pkg : pr.label);
        }
        save(c, map);
        return map.size();
    }

    /** 单应用升级后比对：返回变更并顺手更新基线 */
    public static List<Change> checkAfterUpdate(Context c, String pkg, int newScore) {
        try {
            Map<String, Print> map = load(c);
            Print old = map.get(pkg);
            Print now = print(c, pkg);
            if (now == null) return new ArrayList<Change>();
            now.score = newScore;
            List<Change> changes = diff(old, now);
            map.put(pkg, now);
            save(c, map);
            return changes;
        } catch (Throwable t) {
            return new ArrayList<Change>();
        }
    }

    public static String describe(List<Change> changes, int limit) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        for (Change ch : changes) {
            if (i++ >= limit) break;
            if (sb.length() > 0) sb.append("；");
            sb.append(ch.text);
        }
        return sb.toString();
    }

    public static int maxLevel(List<Change> changes) {
        int l = 0;
        for (Change ch : changes) if (ch.level > l) l = ch.level;
        return l;
    }

    private Baseline() {
    }
}