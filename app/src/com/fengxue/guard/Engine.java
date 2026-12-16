package com.fengxue.guard;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;

import java.io.File;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 查杀引擎 v2：门控计分。
 *
 * 打分不再是把所有命中项直接相加，而是先分两类：
 *   SOFT（能力型）    —— DexClassLoader、exec、可调试标记…工具类合法使用，单独不定罪
 *   HARD（控制链路）  —— "真的实现了无障碍服务 且 申请了无障碍权限" 这类双条件证据
 *
 * hardSum == 0 时分数封顶 35，工具类再降 8 分。这条规则直接解决了
 * MT管理器 100 分、Via 83 分、Termux 63 分、Magisk 53 分那一批误报。
 */
public final class Engine {

    public static final class App {
        public String label = "";
        public String pkg = "";
        public String version = "";
        public String apkPath = "";
        public String sig = "";
        public boolean system;
        public boolean whitelisted;
        public boolean tool;        // 识别为工具类（文件管理器/终端/浏览器/root 工具）
        public boolean ownSigner;   // 与本应用同一签发证书（自己的分支构建）
        public boolean noHard;      // 没有控制链路证据
        public boolean hasNet;      // 有联网权限
        public int score;
        public String level = "安全";
        public final List<Rules.Hit> hits = new ArrayList<Rules.Hit>();
        public final List<String> extra = new ArrayList<String>();
        public DexGraph.Result graph;   // 调用图分析结果（可能为 null）
    }

    public interface Progress {
        void onProgress(int done, int total, String label);
    }

    private static final String[] OFFICIAL_PREFIX = new String[]{
            "com.tencent.mm", "com.tencent.mobileqq", "com.eg.android.AlipayGphone",
            "com.taobao.taobao", "com.jingdong.app.mall", "com.ss.android.ugc.aweme",
            "com.xingin.xhs", "com.smile.gifmaker", "com.alibaba.android.rimet",
            "com.sina.weibo", "com.netease.cloudmusic", "com.tencent.tmgp"
    };

    public static List<App> scanInstalled(Context ctx, Progress p, boolean onlyUser) {
        PackageManager pm = ctx.getPackageManager();
        List<PackageInfo> all = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS
                | PackageManager.GET_SIGNATURES);
        List<App> out = new ArrayList<App>();
        Set<String> white = Whitelist.load(ctx);
        Map<String, String> labelIndex = new HashMap<String, String>();
        int done = 0;
        for (PackageInfo pi : all) {
            if (pi.applicationInfo == null) continue;
            if (pi.packageName.equals(ctx.getPackageName())) continue;
            boolean sys = (pi.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            if (onlyUser && sys) continue;
            done++;
            App a = evaluate(ctx, pi, sys);
            a.whitelisted = white.contains(a.pkg);

            if (!a.whitelisted) {
                String key = a.label.trim();
                if (key.length() >= 2) {
                    String prev = labelIndex.get(key);
                    if (prev == null) {
                        labelIndex.put(key, a.pkg);
                    } else if (!prev.equals(a.pkg)) {
                        // 同名不同包名：可能是仿冒，也可能只是多版本共存，标 HARD 但权重不高
                        a.hits.add(new Rules.Hit(14, "与 " + prev + " 同名不同包名，疑似仿冒或多版本共存", true));
                        finalizeScore(a);
                    }
                }
            }
            if (p != null) p.onProgress(done, all.size(), a.label);
            if (!a.whitelisted) out.add(a);
        }
        Collections.sort(out, new Comparator<App>() {
            @Override
            public int compare(App x, App y) {
                return y.score - x.score;
            }
        });
        return out;
    }

    /** 紧急模式专用：只挑"持有控制面权限"的应用深查，几十个而不是几百个，几十秒内出结果 */
    public static List<App> scanSuspects(Context ctx, Progress p) {
        String[] watch = new String[]{
                "android.permission.SEND_SMS",
                "android.permission.READ_SMS",
                "android.permission.RECEIVE_SMS",
                "android.permission.BIND_ACCESSIBILITY_SERVICE",
                "android.permission.BIND_NOTIFICATION_LISTENER_SERVICE",
                "android.permission.BIND_DEVICE_ADMIN"
        };
        PackageManager pm = ctx.getPackageManager();
        List<PackageInfo> all = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS
                | PackageManager.GET_SIGNATURES);
        List<App> out = new ArrayList<App>();
        Set<String> white = Whitelist.load(ctx);
        int done = 0;
        for (PackageInfo pi : all) {
            if (pi.applicationInfo == null) continue;
            if (pi.packageName.equals(ctx.getPackageName())) continue;
            if ((pi.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
            boolean watchIt = false;
            if (pi.requestedPermissions != null) {
                outer:
                for (String pn : pi.requestedPermissions) {
                    for (String w : watch) {
                        if (w.equals(pn)) {
                            watchIt = true;
                            break outer;
                        }
                    }
                }
            }
            if (!watchIt) continue;
            done++;
            App a = evaluate(ctx, pi, false);
            a.whitelisted = white.contains(a.pkg);
            if (p != null) p.onProgress(done, 0, a.label);
            if (!a.whitelisted) out.add(a);
        }
        Collections.sort(out, new Comparator<App>() {
            @Override
            public int compare(App x, App y) {
                return y.score - x.score;
            }
        });
        return out;
    }

    /** 单包扫描，供行为裁决实时调用（不遍历全表） */
    public static App scanOne(Context ctx, String pkg) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(pkg,
                    PackageManager.GET_PERMISSIONS | PackageManager.GET_SIGNATURES);
            if (pi == null) return null;
            boolean sys = (pi.applicationInfo != null)
                    && ((pi.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0);
            return evaluate(ctx, pi, sys);
        } catch (Throwable t) {
            return null;
        }
    }

    public static App scanApkFile(Context ctx, File f) {
        PackageManager pm = ctx.getPackageManager();
        PackageInfo pi = pm.getPackageArchiveInfo(f.getAbsolutePath(),
                PackageManager.GET_PERMISSIONS | PackageManager.GET_SIGNATURES);
        if (pi == null) {
            App bad = new App();
            bad.label = f.getName();
            bad.pkg = "无法解析";
            bad.apkPath = f.getAbsolutePath();
            bad.score = 60;
            bad.level = "高危";
            bad.hits.add(new Rules.Hit(60, "包结构损坏或人为篡改，无法解析清单", true));
            return bad;
        }
        App a = evaluate(ctx, pi, false);
        a.apkPath = f.getAbsolutePath();
        return a;
    }

    /** 单个包的完整评估。急救页只对少量候选调用它，全盘扫描也走这里。 */
    public static App evaluate(Context ctx, PackageInfo pi, boolean sys) {
        App a = new App();
        a.system = sys;
        a.pkg = pi.packageName == null ? "" : pi.packageName;
        a.version = pi.versionName == null ? "" : pi.versionName;
        try {
            a.label = String.valueOf(pi.applicationInfo.loadLabel(ctx.getPackageManager()));
        } catch (Throwable t) {
            a.label = a.pkg;
        }
        if (a.label == null || a.label.trim().isEmpty()) a.label = a.pkg;
        a.apkPath = pi.applicationInfo == null ? "" : pi.applicationInfo.sourceDir;
        a.sig = sha256(pi.signatures);
        a.tool = Rules.isKnownTool(a.pkg, a.label);

        // 同签发证书 = 同一个人的构建。奶蛙防护这种分支版本功能上一模一样，
        // 按包名硬编码一条条加没完没了，按证书判才是可维护的判据。
        a.ownSigner = a.sig.length() > 0 && a.sig.equals(ownSig(ctx));
        if (a.ownSigner) {
            a.tool = true;
            a.hits.add(0, new Rules.Hit(0, "同一签发证书：这是用本应用证书签过的构建（分支版本），不按木马处置"));
        }

        Set<String> perms = new HashSet<String>();
        List<Rules.Hit> hits = a.hits;

        // ---------- SOFT：权限画像 ----------
        if (pi.requestedPermissions != null) {
            for (String pn : pi.requestedPermissions) {
                perms.add(shortName(pn));
                for (Rules.Perm rp : Rules.PERMS) {
                    if (rp.name.equals(pn)) hits.add(new Rules.Hit(rp.weight, "权限：" + rp.label));
                }
            }
        }

        // ---------- SOFT：能力型特征 ----------
        DexScan.Result dex = null;
        if (a.apkPath != null && a.apkPath.length() > 0) {
            File f = new File(a.apkPath);
            if (f.exists() && f.canRead()) {
                dex = DexScan.scan(f);
                for (Rules.Token t : Rules.TOKENS) {
                    if (DexScan.hit(t, dex)) hits.add(new Rules.Hit(t.weight, "特征码：" + t.label));
                }
                for (String n : dex.notes) a.extra.add(n);

                // ---------- 调用图：敏感 API 是否真的从入口走得到 ----------
                if (dex.dexCount > 0) {
                    DexGraph.Result graph = DexGraph.analyze(f);
                    a.graph = graph;
                    if (graph.chains.isEmpty()) {
                        a.extra.add("调用图：" + graph.methods + " 个方法 / " + graph.edges
                                + " 条调用边，未发现从入口可达的敏感 API");
                    } else {
                        a.extra.add("调用图：" + graph.methods + " 个方法 / " + graph.edges
                                + " 条调用边，发现 " + graph.chains.size() + " 条可达敏感路径");
                        String[] tags = {"SMS_SEND", "SMS_READ", "EXEC", "DEX_LOAD", "NATIVE_LOAD",
                                "PRIVACY", "RECORD", "CAMERA", "HIDE_ICON", "ADMIN"};
                        int[] weights = {26, 18, 14, 12, 12, 8, 8, 6, 14, 10};
                        for (int t = 0; t < tags.length; t++) {
                            if (!graph.has(tags[t])) continue;
                            DexGraph.Chain first = null;
                            for (DexGraph.Chain c : graph.chains) {
                                if (tags[t].equals(c.tag)) {
                                    first = c;
                                    break;
                                }
                            }
                            String path = first == null ? "" : join(first.steps, " → ");
                            boolean hard = t <= 4;   // 短信/执行/加载：真能执行才算硬证
                            hits.add(new Rules.Hit(weights[t],
                                    "可达路径[" + tags[t] + "] " + path, hard));
                        }
                    }
                }
            } else {
                a.extra.add("无读取安装包权限，仅按权限清单评分");
            }
        }

        // ---------- HARD：控制链路（必须"行为 + 权限"同时成立）----------
        if (dex != null) {
            if (dex.implAccessibility && perms.contains("BIND_ACCESSIBILITY_SERVICE")) {
                hits.add(new Rules.Hit(26, "声明并申请了无障碍服务（可读屏、可模拟点击）", true));
            } else if (dex.implAccessibility) {
                hits.add(new Rules.Hit(8, "声明了无障碍服务类，但未申请对应权限"));
            }
            if (dex.implDeviceAdmin && perms.contains("BIND_DEVICE_ADMIN")) {
                hits.add(new Rules.Hit(22, "声明并申请了设备管理器（可锁屏、清数据、防卸载）", true));
            }
            if (dex.implNotifyListener && perms.contains("BIND_NOTIFICATION_LISTENER_SERVICE")) {
                hits.add(new Rules.Hit(20, "声明并申请了通知监听（可截取验证码）", true));
            }
            if (dex.callSmsSend && perms.contains("SEND_SMS")) {
                hits.add(new Rules.Hit(24, "实际调用发短信 API 且持有发送短信权限", true));
            }
            if (dex.callSmsRead && perms.contains("READ_SMS")) {
                hits.add(new Rules.Hit(18, "实际调用读短信 API 且持有读取短信权限", true));
            }
            if (dex.hasXposed || dex.hasFrida) {
                // 模块管理器/框架工具自身内置 Xposed 类属正常，工具类只记能力项
                hits.add(new Rules.Hit(18, "内置 Hook 框架（Xposed / Frida），可篡改其他应用运行时", !a.tool));
            }
            if (dex.useInMemoryDex && dex.dexInAssets) {
                hits.add(new Rules.Hit(16, "内存加载 DEX + assets 内藏 dex，属于典型免杀加载", true));
            }
            boolean controlSurface = dex.implAccessibility || dex.implDeviceAdmin || dex.implNotifyListener;
            if (controlSurface && perms.contains("SYSTEM_ALERT_WINDOW")) {
                hits.add(new Rules.Hit(14, "控制组件 + 悬浮窗：具备锁屏勒索/远程操作结构", true));
            }
        }

        // 组合：只有和 HARD 证据叠加才会显著加分（见 verdict 公式）
        for (Rules.Combo c : Rules.COMBOS) {
            boolean ok = true;
            for (String need : c.need) {
                if (!perms.contains(need)) {
                    ok = false;
                    break;
                }
            }
            if (ok) hits.add(new Rules.Hit(c.weight, "组合：" + c.label));
        }

        // 短信权限 + 联网：单独也算 HARD（这是盗号木马的最小结构）
        boolean smsPerm = perms.contains("SEND_SMS") || perms.contains("READ_SMS") || perms.contains("RECEIVE_SMS");
        a.hasNet = perms.contains("INTERNET");
        if (smsPerm && perms.contains("INTERNET")) {
            hits.add(new Rules.Hit(18, "短信权限 + 联网，具备回传验证码的完整通路", true));
        }

        // 伪冒官方包名
        for (String off : OFFICIAL_PREFIX) {
            if (!a.pkg.equals(off) && a.pkg.startsWith(off + ".")) {
                hits.add(new Rules.Hit(22, "包名伪装：在官方包名 " + off + " 后追加后缀", true));
                break;
            }
        }

        // ---------- 权限与代码不匹配：反射绕不过的矛盾 ----------
        // 逻辑：声明了敏感权限，但整个 dex 里连一条相关类/方法都没有。
        // 正常应用不会这样（要用才声明，声明了总得有调用点）。反射能让 method_ids 里
        // 干净得一尘不染，但消不掉"我在清单里点名要了这个权限"这个事实。
        // 防御误报：工具类、系统应用不判；dex 疑似加壳/藏 assets 时不判（读不全就别下结论）。
        if (dex != null && dex.methodCount > 0 && !a.tool && !sys
                && !dex.looksPacked && !dex.dexInAssets) {
            String[][] should = {
                    {"SEND_SMS", "android/telephony/SmsManager"},
                    {"READ_SMS", "android/provider/Telephony"},
                    {"READ_CONTACTS", "android/provider/ContactsContract"},
                    {"READ_PHONE_STATE", "android/telephony/TelephonyManager"},
                    {"READ_CALL_LOG", "android/provider/CallLog"},
                    {"RECORD_AUDIO", "android/media/MediaRecorder"},
                    {"ACCESS_FINE_LOCATION", "android/location/LocationManager"},
                    {"CAMERA", "android/hardware/Camera"}
            };
            int mismatch = 0;
            StringBuilder names = new StringBuilder();
            for (String[] pair : should) {
                if (!perms.contains(pair[0])) continue;
                if (hasType(dex, pair[1])) continue;
                mismatch++;
                if (names.length() > 0) names.append("、");
                names.append(pair[0]);
            }
            if (mismatch > 0) {
                a.extra.add("权限-代码不匹配：" + mismatch + " 项（" + names + "）");
            }
            if (mismatch >= 3) {
                // 三项以上，再叠加联网：这份权限组合没有任何代码支撑，是典型的高危矛盾
                hits.add(new Rules.Hit(a.hasNet ? 16 : 12,
                        "权限与代码矛盾：" + mismatch + " 个敏感权限在代码里找不到对应调用（"
                                + names + "），反射也无法消除这份声明", a.hasNet));
            } else if (mismatch == 2) {
                hits.add(new Rules.Hit(8,
                        "权限与代码轻微不符：" + names + " 已声明但代码无对应调用"));
            }
        }

        // 可调试标记：只作为参考项（Termux、各类调试版 App 都会有）
        if (pi.applicationInfo != null) {
            if ((pi.applicationInfo.flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                hits.add(new Rules.Hit(4, "标记：可调试（FLAG_DEBUGGABLE），可被调试器附加"));
            }
            if ((pi.applicationInfo.flags & ApplicationInfo.FLAG_TEST_ONLY) != 0) {
                hits.add(new Rules.Hit(2, "标记：测试包（FLAG_TEST_ONLY）"));
            }
        }
        if (sys) a.extra.add("系统应用");

        sortHits(hits);
        finalizeScore(a);
        return a;
    }

    private static void sortHits(List<Rules.Hit> hits) {
        Collections.sort(hits, new Comparator<Rules.Hit>() {
            @Override
            public int compare(Rules.Hit x, Rules.Hit y) {
                if (x.hard != y.hard) return x.hard ? -1 : 1;
                return y.weight - x.weight;
            }
        });
    }

    private static void finalizeScore(App a) {
        sortHits(a.hits);
        int soft = 0, hard = 0;
        for (Rules.Hit h : a.hits) {
            if (h.hard) hard += h.weight;
            else soft += h.weight;
        }
        Rules.Verdict v = Rules.verdict(soft, hard, a.tool, a.hasNet);
        a.score = v.score;
        a.level = v.level;
        a.noHard = hard <= 0;
        if (a.ownSigner) {
            // 证书一样就说"注意"，不判木马：它本来就该有这些权限，判它等于判自己
            if (a.score > 20) a.score = 20;
            a.level = "工具";
        }
    }

    /** 本应用自己的签名哈希，带缓存 */
    private static String ownSig = null;

    public static String ownSig(Context ctx) {
        if (ownSig != null) return ownSig;
        try {
            PackageInfo self = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), PackageManager.GET_SIGNATURES);
            String h = sha256(self.signatures);
            ownSig = h == null ? "" : h;
        } catch (Throwable t) {
            ownSig = "";
        }
        return ownSig;
    }

    /** 这个包是不是拿本应用同一张证书签的（自己的分支构建） */
    public static boolean isOwnSigner(Context ctx, String pkg) {
        if (pkg == null || pkg.length() == 0) return false;
        try {
            String self = ownSig(ctx);
            if (self.length() == 0) return false;
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(pkg, PackageManager.GET_SIGNATURES);
            return self.equals(sha256(pi.signatures));
        } catch (Throwable t) {
            return false;
        }
    }

    private static String shortName(String perm) {
        String p = "android.permission.";
        return perm.startsWith(p) ? perm.substring(p.length()) : perm;
    }

    private static boolean hasType(DexScan.Result dex, String type) {
        if (dex == null || type == null) return true;   // 读不到就当有，宁可放过
        for (String cls : dex.classes) {
            if (cls != null && cls.indexOf(type) >= 0) return true;
        }
        return false;
    }

    private static String join(java.util.List<String> parts, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : parts) {
            if (sb.length() > 0) sb.append(sep);
            sb.append(s);
        }
        return sb.toString();
    }

    private static String sha256(Signature[] sigs) {
        if (sigs == null || sigs.length == 0) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(sigs[0].toByteArray());
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    public static final class Whitelist {
        private static final String SP = "fengxue";
        private static final String KEY = "white";

        public static Set<String> load(Context c) {
            return new HashSet<String>(c.getSharedPreferences(SP, Context.MODE_PRIVATE)
                    .getStringSet(KEY, new HashSet<String>()));
        }

        public static void add(Context c, String pkg) {
            Set<String> s = load(c);
            s.add(pkg);
            c.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putStringSet(KEY, s).apply();
        }

        public static void remove(Context c, String pkg) {
            Set<String> s = load(c);
            s.remove(pkg);
            c.getSharedPreferences(SP, Context.MODE_PRIVATE).edit().putStringSet(KEY, s).apply();
        }
    }

    private Engine() {
    }
}