package com.fengxue.guard;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.graphics.drawable.Drawable;
import android.os.Build;

import java.io.ByteArrayInputStream;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 签名核验。
 *
 * v1.9.1 修正：之前把「证书摘要算法是 MD5/SHA1」当成三级危险，结果把 Chrome、Gboard、
 * Google Play 服务这些系统预装应用全列出来，一口气 163 条，纯属自己吓自己。
 *
 * 事实是：
 * - APK 的完整性强依赖 v2/v3 签名方案，它用 SHA-256 覆盖整个安装包，跟证书自身用的摘要算法无关。
 * - 证书摘要用 MD5/SHA1 只影响「这张证书本身是否容易被伪造」，而伪造了也装不上别人的包
 *   （包名 + 证书必须同时对上，否则系统拒绝覆盖安装）。
 * - 大量 2015 年前签名的系统预装应用、OEM 应用都是 SHA1，完全正常。
 *
 * 所以现在分两档：
 *   需要注意（用户安装 + 调试证书 / 证书解析失败）
 *   仅参考（弱摘要、过期证书，且系统预装的全部归到这一档，不占版面）
 */
public final class SignatureCheck {

    public static final class Flag {
        public String pkg = "";
        public String label = "";
        public Drawable icon;
        public String reason = "";
        public int level = 1;   // 1 参考 2 注意
        public boolean system;
    }

    public static final class Report {
        /** 用户安装的、真的值得看一眼的 */
        public final List<Flag> user = new ArrayList<Flag>();
        /** 系统预装 / 老式证书，仅统计，默认不展开 */
        public final List<Flag> system = new ArrayList<Flag>();

        public int total() {
            return user.size() + system.size();
        }

        public String headline() {
            if (user.isEmpty()) return "没有需要处理的签名问题";
            String s = "发现 " + user.size() + " 个应用需要注意";
            if (!system.isEmpty()) s += "（另有 " + system.size() + " 个系统预装的仅作参考）";
            return s;
        }
    }

    public static Report run(Context c) {
        Report rep = new Report();
        try {
            PackageManager pm = c.getPackageManager();
            List<PackageInfo> all = pm.getInstalledPackages(PackageManager.GET_SIGNATURES);
            long now = System.currentTimeMillis();
            for (PackageInfo pi : all) {
                if (pi == null || pi.packageName == null) continue;
                if (pi.packageName.equals(c.getPackageName())) continue;
                Signature[] sigs = pi.signatures;
                if (sigs == null || sigs.length == 0) continue;

                boolean sys = isSystem(pi);
                String reason = null;
                int level = 1;
                boolean needsAttention = false;
                try {
                    CertificateFactory cf = CertificateFactory.getInstance("X.509");
                    X509Certificate cert = (X509Certificate) cf.generateCertificate(
                            new ByteArrayInputStream(sigs[0].toByteArray()));
                    String subject = cert.getSubjectDN().getName();
                    String algo = String.valueOf(cert.getSigAlgName()).toUpperCase();

                    if (subject.contains("CN=Android Debug")) {
                        reason = "调试证书（CN=Android Debug）：开发者自测签名，正式发布不该这样";
                        level = 2;
                        needsAttention = !sys;
                    } else if (algo.contains("MD5") || algo.contains("SHA1")) {
                        reason = "证书摘要算法 " + algo + "（老式签名），系统预装应用常见，不影响 APK v2/v3 校验";
                        level = 1;
                    }
                    if (reason == null && cert.getNotAfter() != null
                            && cert.getNotAfter().getTime() < now) {
                        reason = "证书已过期（" + String.valueOf(cert.getNotAfter()).substring(0, 10) + "）";
                        level = 1;
                    }
                } catch (Throwable t) {
                    reason = "证书解析失败，安装包可能被改动过";
                    level = 2;
                    needsAttention = true;
                }
                if (reason == null) continue;

                Flag f = new Flag();
                f.pkg = pi.packageName;
                f.reason = reason;
                f.level = level;
                f.system = sys;
                try {
                    f.label = String.valueOf(pm.getApplicationLabel(
                            pm.getApplicationInfo(pi.packageName, 0)));
                } catch (Throwable ignored) {
                    f.label = pi.packageName;
                }
                try {
                    f.icon = pm.getApplicationIcon(pi.packageName);
                } catch (Throwable ignored) {
                }
                if (needsAttention) rep.user.add(f);
                else rep.system.add(f);
            }
            Comparator<Flag> cmp = new Comparator<Flag>() {
                @Override
                public int compare(Flag a, Flag b) {
                    if (a.level != b.level) return b.level - a.level;
                    return a.label.compareToIgnoreCase(b.label);
                }
            };
            Collections.sort(rep.user, cmp);
            Collections.sort(rep.system, cmp);
        } catch (Throwable ignored) {
        }
        return rep;
    }

    private static boolean isSystem(PackageInfo pi) {
        if (pi.applicationInfo == null) return false;
        int flags = pi.applicationInfo.flags;
        if ((flags & ApplicationInfo.FLAG_SYSTEM) != 0) return true;
        if ((flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) return true;
        if (Build.VERSION.SDK_INT >= 21 && pi.applicationInfo.uid < 10000) return true;
        return false;
    }

    private SignatureCheck() {
    }
}