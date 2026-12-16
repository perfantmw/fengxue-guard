package com.fengxue.guard;

import android.content.Context;
import android.content.Intent;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 安全报告：把查杀、权限、自启动、签名、体检、日志汇总成一份纯文本，
 * 可以分享出去，也可以存到应用外部目录里自己看。
 */
public final class Report {

    public static String build(Context c) {
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA);
        sb.append("风雪防护 · 安全报告\n");
        sb.append("生成时间：").append(f.format(new Date())).append('\n');
        sb.append("设备：").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" / Android ").append(Build.VERSION.RELEASE)
                .append("（API ").append(Build.VERSION.SDK_INT).append("）\n");
        sb.append("安全补丁：").append(Build.VERSION.SECURITY_PATCH).append('\n');
        sb.append("版本：").append(appVersion(c)).append('\n');
        sb.append("---\n");

        sb.append("[查杀] 已扫应用 ").append(LogStore.scanned(c)).append(" 个\n");
        sb.append("[防护] DNS 过滤 ").append(DnsFilterService.running ? "开启" : "关闭")
                .append("，累计拦截 ").append(LogStore.blocked(c)).append(" 次\n");

        try {
            List<PermAudit.Group> gs = PermAudit.audit(c);
            sb.append("\n[高权限入口]\n");
            if (gs.isEmpty()) sb.append("  未发现\n");
            for (PermAudit.Group g : gs) {
                sb.append("  ").append(g.title).append("（").append(g.entries.size()).append("）：");
                int i = 0;
                for (PermAudit.Entry e : g.entries) {
                    if (i++ > 0) sb.append("、");
                    if (i > 8) {
                        sb.append("…");
                        break;
                    }
                    sb.append(e.label);
                }
                sb.append('\n');
            }
        } catch (Throwable ignored) {
        }

        try {
            List<BootAudit.Entry> bs = BootAudit.audit(c);
            sb.append("\n[自启动与后台驻留] 共 ").append(bs.size()).append(" 个\n");
            int i = 0;
            for (BootAudit.Entry e : bs) {
                if (i++ >= 10) {
                    sb.append("  …\n");
                    break;
                }
                sb.append("  ").append(e.label).append(" → ");
                for (int k = 0; k < e.ways.size(); k++) {
                    if (k > 0) sb.append("、");
                    sb.append(e.ways.get(k));
                }
                sb.append('\n');
            }
        } catch (Throwable ignored) {
        }

        try {
            SignatureCheck.Report sigs = SignatureCheck.run(c);
            sb.append("\n[签名] ").append(sigs.headline()).append('\n');
            int i = 0;
            for (SignatureCheck.Flag fl : sigs.user) {
                if (i++ >= 10) break;
                sb.append("  ").append(fl.label).append("：").append(fl.reason).append('\n');
            }
            for (SignatureCheck.Flag fl : sigs.system) {
                if (i++ >= 10) break;
                sb.append("  [参考] ").append(fl.label).append("：").append(fl.reason).append('\n');
            }
        } catch (Throwable ignored) {
        }

        try {
            List<Checkup.Item> items = Checkup.run(c);
            int bad = 0;
            for (Checkup.Item it : items) if (it.state > 0) bad++;
            sb.append("\n[系统体检] ").append(items.size()).append(" 项，其中 ")
                    .append(bad).append(" 项需要注意\n");
            for (Checkup.Item it : items) {
                if (it.state == 0) continue;
                sb.append("  · ").append(it.title).append("：").append(it.desc).append('\n');
            }
        } catch (Throwable ignored) {
        }

        sb.append("\n[近期事件]\n");
        try {
            sb.append(LogStore.export(c));
        } catch (Throwable ignored) {
        }
        sb.append("\n---\n由 风雪防护 本地生成，全程离线，未上传任何数据。\n");
        return sb.toString();
    }

    private static String appVersion(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "1.x";
        }
    }

    /** 存一份到外部私有目录（文件管理器可见），返回路径；失败返回 null */
    public static String saveToFile(Context c, String text) {
        try {
            File dir = c.getExternalFilesDir(null);
            if (dir == null) dir = c.getFilesDir();
            SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd-HHmm", Locale.CHINA);
            File out = new File(dir, "fengxue-report-" + f.format(new Date()) + ".txt");
            FileOutputStream fos = new FileOutputStream(out);
            fos.write(text.getBytes("UTF-8"));
            fos.close();
            return out.getAbsolutePath();
        } catch (Throwable t) {
            return null;
        }
    }

    public static void share(Context c, String text) {
        try {
            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("text/plain");
            i.putExtra(Intent.EXTRA_SUBJECT, "风雪防护 · 安全报告");
            i.putExtra(Intent.EXTRA_TEXT, text);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(Intent.createChooser(i, "分享安全报告")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable ignored) {
        }
    }

    private Report() {
    }
}