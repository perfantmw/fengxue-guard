package com.fengxue.guard;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.util.List;

/**
 * 裁决中枢：把行为快照 + 应用静态画像拼成 24 维特征，过本地小模型，
 * 不确定时可选升级到云端模型，最后给出 allow / ask / kill 三种动作。
 */
public final class Judge {

    public static final String ALLOW = "allow";
    public static final String ASK = "ask";
    public static final String KILL = "kill";

    public static final class Verdict {
        public String action = ALLOW;
        public int cls = TinyModel.SAFE;
        public float pMal = 0f;
        public String reason = "";
        public String appLabel = "";
        public String appPkg = "";
        public int appScore = 0;
        public float[] feats;
        public List<TinyModel.Contrib> top;
        public BehaviorWatch.Snapshot snap;
        public boolean cloudTried = false;
        public boolean cloudUsed = false;
        public String cloudReason = "";
        public String cloudError = "";
        public long inferMs = 0;

        /** 一行摘要，用于通知和列表 */
        public String line() {
            return appLabel + " · " + TinyModel.label(cls) + " "
                    + Math.round(pMal * 100) + "% · " + reason;
        }
    }

    private Judge() {
    }

    /** 相册、文件管理器、桌面、系统设置这类"用户自己在动手"的入口 */
    public static boolean isManualApp(Context c, String pkg) {
        if (pkg == null) return false;
        String[] ok = {
                "com.android.gallery3d", "com.google.android.apps.photos",
                "com.miui.gallery", "com.coloros.gallery3d", "com.oplus.gallery",
                "com.huawei.photos", "com.hihonor.photos", "com.sec.android.gallery3d",
                "com.android.documentsui", "com.google.android.documentsui",
                "com.mi.android.globalFileexplorer", "com.android.fileexplorer",
                "com.oplus.filemanager", "com.coloros.filemanager", "com.huawei.hidisk",
                "com.android.settings", "com.android.systemui",
                "com.miui.home", "com.android.launcher3", "com.bbk.launcher2",
                "com.huawei.android.launcher", "com.oppo.launcher", "com.sec.android.app.launcher"
        };
        for (String p : ok) {
            if (pkg.equals(p) || pkg.startsWith(p)) return true;
        }
        return pkg.equals(c.getPackageName());
    }

    /** 拼 24 维特征，顺序必须与 TinyModel.FEAT_NAMES / train_tiny.py 一致 */
    public static float[] features(Context c, BehaviorWatch.Snapshot s, Engine.App app, String fgPkg) {
        float[] x = new float[TinyModel.N_IN];
        x[0] = clamp(s.dels10 / 20f);
        x[1] = clamp(s.burst1s / 8f);
        x[2] = clamp(s.dels10 / 40f);
        x[3] = s.mediaDel ? 1f : 0f;
        x[4] = s.docDel ? 1f : 0f;
        x[5] = s.hiddenDel ? 1f : 0f;
        x[6] = clamp(s.creates10 / 20f);
        x[7] = clamp(s.renames10 / 10f);
        x[8] = clamp((s.distinctDirs - 1) / 3f);
        x[9] = s.dirSensitive;
        x[10] = isManualApp(c, fgPkg) && fgPkg != null && (fgPkg.contains("gallery") || fgPkg.contains("photos")) ? 1f : 0f;
        x[11] = isManualApp(c, fgPkg) && fgPkg != null && (fgPkg.contains("file") || fgPkg.contains("documents")) ? 1f : 0f;
        x[12] = app == null ? 0f : clamp(app.score / 100f);
        x[13] = app != null && hasHard(app) ? 1f : 0f;
        x[14] = app != null && app.tool ? 1f : 0f;
        x[15] = app != null && app.graph != null
                && (app.graph.has("EXEC") || app.graph.has("DEX_LOAD")) ? 1f : 0f;
        x[16] = app != null && isNewInstall(c, app.pkg) ? 1f : 0f;
        x[17] = app != null && fgPkg != null && !fgPkg.equals(app.pkg) ? 1f : 0f;
        x[18] = s.screenOff ? 1f : 0f;
        x[19] = s.screenOff ? 1f : (isManualApp(c, fgPkg) ? 0.1f : 0.8f);
        x[20] = s.night ? 1f : 0f;
        x[21] = app != null && hasPerm(c, app.pkg, "android.permission.MANAGE_EXTERNAL_STORAGE") ? 1f : 0f;
        x[22] = app != null && app.system ? 1f : 0f;
        x[23] = s.inAndroidData ? 1f : 0f;
        return x;
    }

    public static Verdict decide(Context c, BehaviorWatch.Snapshot s) {
        return decide(c, s, false);
    }

    public static Verdict decide(Context c, BehaviorWatch.Snapshot s, boolean allowCloud) {
        Verdict v = new Verdict();
        v.snap = s;
        TinyModel.load(c);

        String fg = s.fgPkg;
        if (fg == null || fg.length() == 0) {
            // 认不出前台：保守但不动手，只提示
            v.action = ASK;
            v.reason = "认不出前台应用（可能缺使用情况访问权限），只提示不拦截";
            v.appLabel = "未知应用";
            v.feats = new float[TinyModel.N_IN];
            v.top = new java.util.ArrayList<TinyModel.Contrib>();
            return v;
        }

        Engine.App app = null;
        try {
            app = Engine.scanOne(c, fg);
        } catch (Throwable ignored) {
        }
        if (app != null) {
            v.appLabel = app.label;
            v.appPkg = app.pkg;
            v.appScore = app.score;
        } else {
            v.appLabel = s.fgLabel.length() > 0 ? s.fgLabel : fg;
            v.appPkg = fg;
        }

        float[] x = features(c, s, app, fg);
        v.feats = x;
        long t0 = System.currentTimeMillis();
        float[] p = TinyModel.infer(x);
        v.inferMs = System.currentTimeMillis() - t0;
        v.pMal = p[TinyModel.MALICIOUS];
        int best = 0;
        for (int i = 1; i < p.length; i++) if (p[i] > p[best]) best = i;
        v.cls = best;
        v.top = TinyModel.explain(x, 3);

        // 1) 用户自己在动手：相册、文件管理器、系统设置、桌面 —— 一律放行
        if (isManualApp(c, fg)) {
            v.action = ALLOW;
            v.cls = TinyModel.SAFE;
            v.reason = "前台是相册/文件管理器/系统界面，判定为用户主动操作";
            return v;
        }
        // 2) 白名单、系统应用、自己
        if (fg.equals(c.getPackageName())) {
            v.action = ALLOW;
            v.reason = "本应用自身";
            return v;
        }
        if (app != null && app.system) {
            v.action = ALLOW;
            v.reason = "系统应用，不介入";
            return v;
        }
        if (Engine.Whitelist.load(c).contains(fg)) {
            v.action = ALLOW;
            v.reason = "在白名单里";
            return v;
        }

        // 3) 本地模型判定
        if (v.pMal >= 0.70f) {
            v.action = KILL;
            v.reason = topReason(v) + "（本地模型 " + Math.round(v.pMal * 100) + "% 恶意）";
        } else if (v.pMal >= 0.42f) {
            // 4) 模糊区间：能连云端就问一句，问不到就只警告不动手
            if (allowCloud && CloudJudge.configured(c)) {
                v.cloudTried = true;
                String prompt = CloudJudge.buildPrompt(app == null ? fg : app.pkg,
                        v.appLabel, v.appScore, x, s.summary);
                CloudJudge.Result r = CloudJudge.ask(c, prompt);
                if (r.ok()) {
                    v.cloudUsed = true;
                    v.cloudReason = r.reason;
                    if (r.cls == TinyModel.MALICIOUS) {
                        // 云模型是被应用自己产生的文本喂出来的，结论不能单独定谳：
                        // 本地分也得接近拦截线（>=0.60）才真动手，否则只升到「问用户」。
                        if (v.pMal >= 0.60f) {
                            v.action = KILL;
                            v.reason = "云端模型判恶意：" + r.reason;
                            v.cls = TinyModel.MALICIOUS;
                            v.pMal = Math.max(v.pMal, 0.75f);
                        } else {
                            v.action = ASK;
                            v.reason = "云端判恶意但本地证据偏弱（"
                                    + Math.round(v.pMal * 100) + "%），交给你决定：" + r.reason;
                        }
                        return v;
                    } else if (r.cls == TinyModel.SAFE) {
                        v.action = ALLOW;
                        v.reason = "云端模型判正常：" + r.reason;
                        v.cls = TinyModel.SAFE;
                        return v;
                    }
                    v.action = ASK;
                    v.reason = "本地与云端都判可疑：" + r.reason;
                    return v;
                }
                v.cloudError = r.error;
            }
            v.action = ASK;
            v.reason = topReason(v) + "（本地模型 " + Math.round(v.pMal * 100) + "%，证据不足未直接拦截）";
        } else {
            v.action = ALLOW;
            v.reason = "行为未达拦截线（" + Math.round(v.pMal * 100) + "%）";
        }
        return v;
    }

    private static String topReason(Verdict v) {
        if (v.top == null || v.top.isEmpty()) return v.snap == null ? "" : v.snap.summary;
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (TinyModel.Contrib ct : v.top) {
            if (n++ >= 2) break;
            if (sb.length() > 0) sb.append("、");
            sb.append(ct.name);
        }
        sb.append(" 异常");
        return sb.toString();
    }

    private static boolean hasHard(Engine.App a) {
        if (a.hits == null) return false;
        for (Rules.Hit h : a.hits) if (h.hard) return true;
        return false;
    }

    private static boolean isNewInstall(Context c, String pkg) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(pkg, 0);
            return System.currentTimeMillis() - pi.firstInstallTime < 24L * 3600 * 1000;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean hasPerm(Context c, String pkg, String perm) {
        try {
            return c.getPackageManager().checkPermission(perm, pkg)
                    == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private static float clamp(float v) {
        if (v < 0f) return 0f;
        if (v > 1f) return 1f;
        return v;
    }
}